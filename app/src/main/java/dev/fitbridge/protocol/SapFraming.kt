package dev.fitbridge.protocol

/**
 * Builds and parses Samsung Accessory Protocol frames carried over BLE.
 *
 * Frame layout:
 * ```
 * frame  = prefix | body | crc16(body)          CRC-16/ARC, big-endian
 * prefix = [len, len]                            when transport MTU < 256
 *        = [lenHi, lenLo, crc16(len) BE]         otherwise
 * body   = [flags, seq, svc, svc, payload…]      SINGLE (flags=0, seq=0x40)
 *        = [flags, seq, payload…]                FIRST/CONTINUE/LAST fragments
 * ```
 * In fragment frames, flags bits 1..2 carry the kind (1 first, 2 continue,
 * 3 last) and the sequence byte carries the stream and fragment number.
 */
object SapFraming {

    const val KIND_SINGLE = 0
    const val KIND_FIRST = 1
    const val KIND_CONTINUE = 2
    const val KIND_LAST = 3

    const val MAX_MESSAGE = 4096
    const val MAX_FRAGMENTS = 16

    private const val SEQ_SINGLE = 0x40

    data class Frame(val flags: Int, val sequence: Int, val body: ByteArray) {
        val kind: Int get() = (flags shr 1) and 0x03
        override fun equals(other: Any?): Boolean =
            other is Frame && flags == other.flags &&
                sequence == other.sequence && body.contentEquals(other.body)

        override fun hashCode(): Int =
            ((flags * 31 + sequence) * 31 + body.contentHashCode())
    }

    /** Prefix for a body of [length] bytes at the given transport MTU. */
    private fun prefix(length: Int, transportMtu: Int): ByteArray {
        val bigEndian =
            byteArrayOf(((length shr 8) and 0xFF).toByte(), (length and 0xFF).toByte())
        return if (transportMtu < 256) {
            byteArrayOf(bigEndian[1], bigEndian[1])
        } else {
            val crc = Crc16.compute(bigEndian)
            byteArrayOf(bigEndian[0], bigEndian[1], (crc shr 8).toByte(), crc.toByte())
        }
    }

    private fun seal(body: ByteArray, transportMtu: Int): ByteArray {
        val crc = Crc16.compute(body)
        return prefix(body.size, transportMtu) + body +
            byteArrayOf((crc shr 8).toByte(), crc.toByte())
    }

    /** Builds a single (unfragmented) frame carrying a [service] message. */
    fun single(service: Int, message: ByteArray, transportMtu: Int): ByteArray {
        require(message.size <= MAX_MESSAGE) { "message too large" }
        val body = byteArrayOf(
            0, SEQ_SINGLE.toByte(), service.toByte(), service.toByte(),
        ) + message
        return seal(body, transportMtu)
    }

    /**
     * Splits a [service] message into fragments that each fit in one BLE
     * write of [transportMtu] bytes and returns the sealed frames in order.
     */
    fun fragment(service: Int, message: ByteArray, transportMtu: Int): List<ByteArray> {
        require(message.size <= MAX_MESSAGE) { "message too large" }
        val prefixSize = if (transportMtu < 256) 2 else 4
        val trailerSize = 2
        // Header for the first fragment is 4 bytes (flags, seq, svc lo, svc hi),
        // for the rest 2 bytes (flags, seq).
        val firstCapacity = transportMtu - prefixSize - trailerSize - 4
        val restCapacity = transportMtu - prefixSize - trailerSize - 2
        require(firstCapacity > 0) { "MTU too small" }

        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        var fragmentNo = 0
        var first = true
        while (offset < message.size) {
            val capacity = if (first) firstCapacity else restCapacity
            val take = minOf(capacity, message.size - offset)
            chunks.add(message.copyOfRange(offset, offset + take))
            offset += take
            fragmentNo++
            first = false
        }
        require(chunks.size <= MAX_FRAGMENTS) { "too many fragments" }
        if (chunks.size == 1) return listOf(single(service, message, transportMtu))

        return chunks.mapIndexed { index, chunk ->
            val kind = when (index) {
                0 -> KIND_FIRST
                chunks.lastIndex -> KIND_LAST
                else -> KIND_CONTINUE
            }
            val flags = kind shl 1
            // Stream 0, fragment number in the low nibble.
            val seq = index and 0x0F
            val header = if (index == 0) {
                byteArrayOf(flags.toByte(), seq.toByte(), service.toByte(), service.toByte())
            } else {
                byteArrayOf(flags.toByte(), seq.toByte())
            }
            seal(header + chunk, transportMtu)
        }
    }

    /** A received frame: prefix and CRC already validated. */
    data class Parsed(
        val service: Int?,
        val payload: ByteArray,
        val kind: Int,
        val fragment: Int = 0,
    )

    /** Parses one received frame at the given transport MTU. */
    fun parse(frame: ByteArray, transportMtu: Int): Parsed {
        val prefixSize = if (transportMtu < 256) 2 else 4
        require(frame.size >= prefixSize + 2) { "frame too short" }
        val length = if (transportMtu < 256) {
            frame[0].toInt() and 0xFF
        } else {
            val declared = byteArrayOf(frame[0], frame[1])
            val prefixCrc = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
            require(Crc16.compute(declared) == prefixCrc) { "prefix CRC mismatch" }
            ((frame[0].toInt() and 0xFF) shl 8) or (frame[1].toInt() and 0xFF)
        }
        require(frame.size >= prefixSize + length + 2) { "frame shorter than declared length" }
        val body = frame.copyOfRange(prefixSize, prefixSize + length)
        val expected = ((frame[prefixSize + length].toInt() and 0xFF) shl 8) or
            (frame[prefixSize + length + 1].toInt() and 0xFF)
        require(Crc16.compute(body) == expected) { "CRC mismatch" }

        val flags = body[0].toInt() and 0xFF
        val kind = (flags shr 1) and 0x03
        val fragment = body[1].toInt() and 0x0F
        return if (kind == KIND_SINGLE) {
            Parsed(body[2].toInt() and 0xFF, body.copyOfRange(4, body.size), kind, fragment)
        } else {
            val payloadStart = if (kind == KIND_FIRST) 4 else 2
            val service = if (kind == KIND_FIRST) body[2].toInt() and 0xFF else null
            Parsed(service, body.copyOfRange(payloadStart, body.size), kind, fragment)
        }
    }
}
