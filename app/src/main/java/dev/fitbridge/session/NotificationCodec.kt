package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages

/**
 * Notification agent (SAP service 7): capability exchange, forwarding phone
 * notifications to the band, and the band's commands back to the phone.
 */
object NotificationCodec {

    /**
     * Longest reply text the band accepts for a notification: its display
     * shows only a few lines and the payload length is a single byte, so
     * anything longer is cut on a code-point boundary by [parseBandCommand].
     */
    const val REPLY_MAX_BYTES = 100

    object Command {
        const val NEW = 0
        const val DELETE_FROM_MOBILE = 1
        const val DELETE_FROM_BAND = 2
        const val APP_ICON_REQUEST = 3
        const val SHOW_ON_DEVICE = 4
        const val NEW_SILENT = 5
        const val CLEAR_ALL_FROM_MOBILE = 8
        const val CLEAR_ALL_FROM_BAND = 9
        const val ACTION = 10
    }

    /** Fixed request id 13: the band answers with its icon capability. */
    fun capabilityRequest(): ByteArray = byteArrayOf(0x0D)

    data class Capability(val iconFormat: Int, val sizes: List<Int>)

    /** Parses the band's reply `4D <count> 05 <format> 06 <n> <sizes…>`. */
    fun parseCapability(payload: ByteArray): Capability? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if ((header and 0x3F) != 13) return null
        var format = 0
        var sizes = emptyList<Int>()
        // Byte 1 is the param count; pairs start at index 2.
        var i = 2
        while (i < payload.size) {
            val id = payload[i].toInt() and 0xFF
            i++
            when (id) {
                5 -> {
                    if (i >= payload.size) return null
                    format = payload[i].toInt() and 0xFF
                    i++
                }
                6 -> {
                    if (i >= payload.size) return null
                    val n = payload[i].toInt() and 0xFF
                    i++
                    if (i + n > payload.size) return null
                    sizes = (0 until n).map { payload[i + it].toInt() and 0xFF }
                    i += n
                }
                // Unknown id: skip one byte and resynchronise, the reply
                // interleaves ids we do not care about.
                else -> i++
            }
        }
        return Capability(format, sizes)
    }

    data class Incoming(
        val sequence: Int,
        val title: String,
        val body: String,
        val appName: String,
        val packageName: String,
        val whenMillis: Long,
        val category: String? = null,
        val canReply: Boolean = false,
        val popup: Boolean = true,
        val iconUrl: String? = null,
        val iconNewlyAdded: Boolean = false,
        val iconBinary: ByteArray? = null,
    )

    /**
     * Builds the new-notification message:
     * `80|cmd <count> 00 01 01 <seq LE32> 06 <appId> 02 <millis LE64>
     *  03 <title> 04 <len16> <body> 0e <appName> 0f 01 10 00 [0c cat] [0d 01]
     *  [07 <len32> <icon>] [09 <iconUrl>] [13 01] 12 <pkg>`.
     * Param 1 carries the notification sequence; the app id travels as a
     * string in param 6. [Incoming.iconUrl] is announced in param 9 so the
     * band can request the icon back with notification id 3, while a mono
     * [Incoming.iconBinary] travels inline in param 7.
     */
    fun buildNotification(appId: Int, n: Incoming): ByteArray {
        val command = if (n.popup) Command.NEW else Command.NEW_SILENT
        var count = 10
        if (!n.category.isNullOrBlank()) count++
        if (n.canReply) count++
        if (n.iconUrl != null) count++
        if (n.iconUrl != null && n.iconNewlyAdded) count++
        if (n.iconBinary != null) count++

        val out = mutableListOf<Byte>()
        out.add((0x80 or command).toByte())
        out.add(count.toByte())

        out.add(0); out.add(1)
        out.add(1); repeat(4) { out.add((n.sequence shr (8 * it)).toByte()) }
        out.add(6); out.add(appId.toString().length.toByte())
        appId.toString().forEach { out.add(it.code.toByte()) }
        out.add(2); repeat(8) { out.add((n.whenMillis shr (8 * it)).toByte()) }
        appendString(out, 3, n.title, 60)
        // Body uses a two-byte little-endian length.
        val body = truncateUtf8(n.body, 100).toByteArray(Charsets.UTF_8)
        out.add(4); out.add((body.size and 0xFF).toByte()); out.add(((body.size shr 8) and 0xFF).toByte())
        body.forEach { out.add(it) }
        appendString(out, 14, n.appName, 60)
        out.add(15); out.add(1)
        out.add(16); out.add(0)
        if (!n.category.isNullOrBlank()) appendString(out, 12, n.category, 60)
        if (n.canReply) { out.add(13); out.add(1) }
        n.iconBinary?.let { icon ->
            out.add(7)
            repeat(4) { out.add((icon.size shr (8 * it)).toByte()) }
            icon.forEach { out.add(it) }
        }
        if (n.iconUrl != null) {
            appendString(out, 9, n.iconUrl, 60)
            if (n.iconNewlyAdded) { out.add(19); out.add(1) }
        }
        appendString(out, 18, n.packageName, 60)
        return out.toByteArray()
    }

    private fun appendString(out: MutableList<Byte>, id: Int, value: String, max: Int) {
        val bytes = truncateUtf8(value, max).toByteArray(Charsets.UTF_8)
        out.add(id.toByte())
        out.add(bytes.size.toByte())
        bytes.forEach { out.add(it) }
    }

    /** Cuts on a code-point boundary so no UTF-8 sequence is split. */
    fun truncateUtf8(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        val builder = StringBuilder()
        var used = 0
        for (codePoint in value.codePoints()) {
            val text = String(Character.toChars(codePoint))
            val size = text.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            builder.append(text)
            used += size
        }
        return builder.toString()
    }

    data class Ack(val sequence: Int, val accepted: Boolean)

    /** Parses `40 01 <seq LE32> 0B <result>`; result 1 means accepted. */
    fun parseAck(payload: ByteArray): Ack? {
        if (payload.size != 8) return null
        if ((payload[0].toInt() and 0xFF) != 0x40) return null
        if ((payload[1].toInt() and 0xFF) != 1) return null
        if ((payload[6].toInt() and 0xFF) != 11) return null
        val sequence = le32(payload, 2)
        return Ack(sequence, (payload[7].toInt() and 0xFF) == 1)
    }

    sealed interface BandCommand {
        data class Delete(val sequence: Int) : BandCommand
        data object ClearAll : BandCommand
        data class ShowOnPhone(val sequence: Int) : BandCommand
        data class Reply(val sequence: Int, val text: String) : BandCommand
    }

    /** Interprets a band-originated notification message, if it is one. */
    fun parseBandCommand(payload: ByteArray): BandCommand? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if (header and 0x40 != 0) return null // responses only
        return when (header and 0x3F) {
            Command.DELETE_FROM_BAND -> sequenceOf(payload)?.let { BandCommand.Delete(it) }
            Command.CLEAR_ALL_FROM_BAND -> BandCommand.ClearAll
            Command.SHOW_ON_DEVICE -> sequenceOf(payload)?.let { BandCommand.ShowOnPhone(it) }
            Command.ACTION -> parseReply(payload)
            else -> null
        }
    }

    /** The band embeds the sequence as byte 1 followed by a 32-bit LE value. */
    private fun sequenceOf(payload: ByteArray): Int? {
        for (i in 1..payload.size - 5) {
            if ((payload[i].toInt() and 0xFF) == 1) {
                val value = le32(payload, i + 1)
                if (value > 0) return value
            }
        }
        return null
    }

    /**
     * Reply command (header id 10): param 1 = notification sequence (four
     * bytes LE, as in every other agent-7 message), param 10 = reply text with
     * a one-byte length. Both fixed (`0A 01 <seq> 0A <len> <text>`) and
     * variable (`8A <count> …`) headers occur, so parameters are walked one by
     * one, skipping the count byte when bit 7 is set. Walking by id stops a
     * sequence byte that happens to equal 10 from being read as the text
     * parameter. The text is cut to [REPLY_MAX_BYTES].
     */
    private fun parseReply(payload: ByteArray): BandCommand.Reply? {
        val variable = payload[0].toInt() and 0x80 != 0
        var i = if (variable) 2 else 1
        var sequence = 0
        var text: String? = null
        while (i < payload.size) {
            val id = payload[i].toInt() and 0xFF
            i++
            when (id) {
                1 -> {
                    if (i + 4 > payload.size) break
                    sequence = le32(payload, i)
                    i += 4
                }
                10 -> {
                    if (i >= payload.size) break
                    val length = payload[i].toInt() and 0xFF
                    i++
                    if (i + length > payload.size) break
                    text = String(payload, i, length, Charsets.UTF_8)
                    i += length
                }
                // Unknown id: its value is a single byte in every observed
                // command (00 01, 0f 01, 10 00 …), so step over it.
                else -> i++
            }
        }
        if (sequence <= 0) return null
        val reply = text?.let { truncateUtf8(it, REPLY_MAX_BYTES) } ?: return null
        if (reply.isBlank()) return null
        return BandCommand.Reply(sequence, reply)
    }

    /**
     * Chunked icon transfer ack from the band: `3E <version<<3 | result>`.
     * Id 62 is only ever used by that ack, so the id alone identifies it.
     */
    fun isIconChunkAck(payload: ByteArray): Boolean =
        payload.size >= 2 && (payload[0].toInt() and 0xFF) == 0x3E

    /**
     * The band asks for an announced icon: header id 3 (request), then
     * `09 <len> <APP_ICON_id>` and `23 <size>`. Returns the URL and size.
     *
     * Parameters are walked one by one, so extra ids or a different order do
     * not hide the request; a variable-format header carries a count byte
     * first. Responses (bit 6 set) are rejected: they are ours, not the band's.
     */
    fun parseIconRequest(payload: ByteArray): Pair<String, Int>? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if ((header and 0x3F) != Command.APP_ICON_REQUEST) return null
        if (header and 0x40 != 0) return null // requests only
        var i = 1
        if (header and 0x80 != 0) i++ // variable format: skip the param count
        var url: String? = null
        var size = 35
        while (i < payload.size) {
            val id = payload[i].toInt() and 0xFF
            i++
            when (id) {
                9 -> {
                    if (i >= payload.size) break
                    val length = payload[i].toInt() and 0xFF
                    i++
                    if (i + length > payload.size) break
                    url = String(payload, i, length, Charsets.UTF_8)
                    i += length
                }
                35 -> {
                    if (i >= payload.size) break
                    size = payload[i].toInt() and 0xFF
                    i++
                }
                // Unknown id: its value is a single byte in every observed
                // request, so step over it and resynchronise.
                else -> i++
            }
        }
        return url?.takeIf { it.startsWith("APP_ICON_") && size in 16..112 }?.let { it to size }
    }

    /**
     * One icon transfer at a time, split into `3F` chunks of at most
     * [maxPacket] bytes:
     * `3F <version<<3 | flag> <chunkNumber LE32> <data>`, flag 0 = first,
     * 1 = middle, 2 = last. The whole batch is written back to back and the
     * band acks it once with `3E <version<<3 | result>` (result 0 = failure).
     * Per-chunk acks never arrive, so the batch is the unit of progress.
     */
    class IconChunker(private val maxPacket: Int = 980) {

        sealed interface AckResult {
            /** The ack was accepted: the batch was delivered. */
            data object Done : AckResult
            /** The band rejected the transfer. */
            data class Failed(val result: Int) : AckResult
            /** Not an ack for the batch in flight (or no job): do nothing. */
            data object Ignored : AckResult
        }

        /** Header size of a `3F` chunk: id, flag byte and chunk number. */
        private val headerSize = 6

        private var batch: List<ByteArray>? = null
        private var version = -1

        val active: Boolean get() = batch != null

        init {
            require(maxPacket > headerSize) { "packet too small" }
        }

        /**
         * Starts a job and returns all its chunks (flag 0 first, 2 last), or
         * null when one is already running or [data] fits in a single packet.
         */
        fun start(data: ByteArray): List<ByteArray>? {
            if (batch != null) return null
            if (data.size <= maxPacket) return null
            version = (version + 1) and 0x1F
            val capacity = maxPacket - headerSize
            val chunks = mutableListOf<ByteArray>()
            var offset = 0
            var number = 0
            while (offset < data.size) {
                val count = minOf(capacity, data.size - offset)
                val flag = when {
                    number == 0 -> 0
                    offset + count == data.size -> 2
                    else -> 1
                }
                val chunk = ByteArray(headerSize + count)
                chunk[0] = 0x3F
                chunk[1] = ((version shl 3) or flag).toByte()
                chunk[2] = number.toByte()
                chunk[3] = (number ushr 8).toByte()
                chunk[4] = (number ushr 16).toByte()
                chunk[5] = (number ushr 24).toByte()
                data.copyInto(chunk, headerSize, offset, offset + count)
                chunks += chunk
                offset += count
                number++
            }
            batch = chunks
            return chunks
        }

        /** Handles the band ack for the batch in flight. */
        fun acknowledge(message: ByteArray): AckResult {
            if (batch == null) return AckResult.Ignored
            if (message.size < 2 || (message[0].toInt() and 0xFF) != 0x3E) {
                return AckResult.Ignored
            }
            val flag = message[1].toInt() and 0xFF
            if ((flag ushr 3) != version) return AckResult.Ignored // stale ack
            batch = null
            val result = flag and 0x07
            return if (result == 0) AckResult.Failed(result) else AckResult.Done
        }

        /** Drops the job after a missing ack. Returns true if one was running. */
        fun timeout(): Boolean {
            if (batch == null) return false
            batch = null
            return true
        }

        /** Forgets the job, e.g. when the band disconnects. */
        fun reset() {
            batch = null
        }
    }

    /** Reply to an icon request: `43 09 <url> 07 <len32> <raw> 23 <size LE32>`. */
    fun iconResponse(url: String, rawImage: ByteArray, size: Int): ByteArray {
        val out = mutableListOf<Byte>()
        out.add((0x40 or Command.APP_ICON_REQUEST).toByte())
        val urlBytes = url.toByteArray(Charsets.UTF_8)
        out.add(9); out.add(urlBytes.size.toByte()); urlBytes.forEach { out.add(it) }
        out.add(7)
        repeat(4) { out.add((rawImage.size shr (8 * it)).toByte()) }
        rawImage.forEach { out.add(it) }
        out.add(35)
        repeat(4) { out.add((size shr (8 * it)).toByte()) }
        return out.toByteArray()
    }

    /** Phone tells the band a notification was dismissed: `01 01 <seq LE32>`. */
    fun deleteFromMobile(sequence: Int): ByteArray = byteArrayOf(
        0x01, 0x01,
        (sequence and 0xFF).toByte(), ((sequence shr 8) and 0xFF).toByte(),
        ((sequence shr 16) and 0xFF).toByte(), ((sequence shr 24) and 0xFF).toByte(),
    )

    /** Phone clears all notifications on the band: `08`. */
    fun clearAllFromMobile(): ByteArray = byteArrayOf(0x08)

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
