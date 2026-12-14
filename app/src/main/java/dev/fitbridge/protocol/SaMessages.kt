package dev.fitbridge.protocol

/**
 * Encodes and decodes Samsung "SAMessageData" payloads.
 *
 * The first byte is a header: `format<<7 | type<<6 | messageId`.
 * Fixed format params use their implicit type; variable format starts with
 * the param count and then `id` + value pairs.
 */
object SaMessages {

    const val FORMAT_FIXED = 0
    const val FORMAT_VARIABLE = 1
    const val TYPE_REQUEST = 0
    const val TYPE_RESPONSE = 1

    /** Builds a variable-format request header for a message id. */
    fun variableRequest(messageId: Int): Int =
        (FORMAT_VARIABLE shl 7) or (TYPE_REQUEST shl 6) or (messageId and 0x3F)

    /** Builds a variable-format response header for a message id. */
    fun variableResponse(messageId: Int): Int =
        (FORMAT_VARIABLE shl 7) or (TYPE_RESPONSE shl 6) or (messageId and 0x3F)

    fun header(messageId: Int, variable: Boolean): Int =
        ((if (variable) 1 else 0) shl 7) or (messageId and 0x3F)

    fun isResponse(header: Int): Boolean = header and 0x40 != 0
    fun messageId(header: Int): Int = header and 0x3F

    class Builder(private val header: Int) {
        private val out = mutableListOf<Byte>()
        private var params = 0
        private var wroteCount = false

        private fun ensureCount() {
            if (!wroteCount) {
                out.add(0)
                params = 0
                wroteCount = true
            }
        }

        private fun param(id: Int) {
            ensureCount()
            out.add(id.toByte())
            params++
            if (params > 0xFF) error("too many params")
            out[0] = params.toByte()
        }

        fun byte(id: Int, value: Int) = apply {
            param(id)
            out.add(value.toByte())
        }

        fun short(id: Int, value: Int) = apply {
            param(id)
            out.add(value.toByte())
            out.add((value shr 8).toByte())
        }

        fun int(id: Int, value: Int) = apply {
            param(id)
            repeat(4) { out.add((value shr (8 * it)).toByte()) }
        }

        fun long(id: Int, value: Long) = apply {
            param(id)
            repeat(8) { out.add((value shr (8 * it)).toByte()) }
        }

        fun string(id: Int, value: String) = apply {
            val bytes = value.toByteArray(Charsets.UTF_8)
            param(id)
            out.add(bytes.size.toByte())
            bytes.forEach { out.add(it) }
        }

        fun rawBytes(id: Int, bytes: ByteArray) = apply {
            param(id)
            bytes.forEach { out.add(it) }
        }

        fun build(): ByteArray {
            if (header and 0x80 != 0 && !wroteCount) {
                // Variable format with no params still needs its count byte.
                return byteArrayOf(header.toByte(), 0)
            }
            return byteArrayOf(header.toByte()) + out
        }
    }

    fun builder(header: Int) = Builder(header)

    /** A decoded param: [id] with the raw value bytes following it. */
    data class Param(val id: Int, val value: ByteArray) {
        fun asByte(): Int = value.firstOrNull()?.toInt()?.and(0xFF) ?: 0
        fun asShort(): Int =
            (value.getOrElse(0) { 0 }.toInt() and 0xFF) or
                ((value.getOrElse(1) { 0 }.toInt() and 0xFF) shl 8)
        fun asInt(): Int = value.foldIndexed(0) { i, acc, b ->
            acc or ((b.toInt() and 0xFF) shl (8 * i))
        }
        fun asLong(): Long = value.foldIndexed(0L) { i, acc, b ->
            acc or ((b.toLong() and 0xFF) shl (8 * i))
        }
        fun asString(): String = String(value, Charsets.UTF_8)
    }

    /**
     * Decodes a variable-format message with a known param layout: each id is
     * mapped to a size, or to [ParamSize.VARIABLE] when it is length-prefixed
     * text. Unknown ids stop decoding.
     */
    sealed interface ParamSize {
        data object One : ParamSize
        data object Two : ParamSize
        data object Four : ParamSize
        data object Eight : ParamSize
        data object Variable : ParamSize
    }

    fun decode(message: ByteArray, sizes: Map<Int, ParamSize>): List<Param> {
        if (message.isEmpty()) return emptyList()
        val header = message[0].toInt() and 0xFF
        val variable = header and 0x80 != 0
        // Variable format carries a param count after the header; fixed format
        // has no count and simply lists id/value pairs until the end.
        val count = if (variable) {
            if (message.size < 2) return emptyList()
            message[1].toInt() and 0xFF
        } else {
            Int.MAX_VALUE
        }
        val params = mutableListOf<Param>()
        var offset = if (variable) 2 else 1
        var index = 0
        while (index < count && offset < message.size) {
            val id = message[offset].toInt() and 0xFF
            offset++
            val size = when (val s = sizes[id]) {
                null -> return params
                ParamSize.One -> 1
                ParamSize.Two -> 2
                ParamSize.Four -> 4
                ParamSize.Eight -> 8
                ParamSize.Variable -> {
                    if (offset >= message.size) return params
                    message[offset].toInt() and 0xFF
                }
            }
            if (offset + size > message.size) return params
            params.add(Param(id, message.copyOfRange(offset, offset + size)))
            offset += size
            index++
        }
        return params
    }
}
