package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCodecTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesCapability() {
        // Real reply shape: pairs of id/value; param 5 = icon format,
        // param 6 = count + sizes.
        val payload = hex("4d08000101010201030104010503070106023470")
        val cap = NotificationCodec.parseCapability(payload)
        assertEquals(3, cap?.iconFormat)
        assertEquals(listOf(52, 112), cap?.sizes)
    }

    @Test
    fun parsesAck() {
        val ack = NotificationCodec.parseAck(hex("40012a0000000b01"))
        assertEquals(42, ack?.sequence)
        assertTrue(ack?.accepted == true)
        assertNull(NotificationCodec.parseAck(hex("40012a")))
    }

    @Test
    fun buildsNotificationWithExpectedHeader() {
        val message = NotificationCodec.buildNotification(
            appId = 20,
            NotificationCodec.Incoming(
                sequence = 42,
                title = "Тест",
                body = "Привет",
                appName = "Fit3",
                packageName = "io.test",
                whenMillis = 1234,
            ),
        )
        assertEquals(0x80, message[0].toInt() and 0xFF)
        assertEquals(10, message[1].toInt() and 0xFF)
        assertTrue(message.size < 300)
        // package name is the last param: id 18, then a length byte and the text
        val pkg = "io.test".toByteArray()
        val tail = message.copyOfRange(message.size - pkg.size - 2, message.size)
        assertEquals(18, tail[0].toInt() and 0xFF)
        assertEquals(pkg.size, tail[1].toInt() and 0xFF)
        assertArrayEquals(pkg, tail.copyOfRange(2, tail.size))
    }

    @Test
    fun sequenceGoesIntoParamOneAndAppIdIntoParamSix() {
        val message = NotificationCodec.buildNotification(
            appId = 20,
            NotificationCodec.Incoming(
                sequence = 0x2A,
                title = "T",
                body = "B",
                appName = "A",
                packageName = "io.test",
                whenMillis = 0,
            ),
        )
        // 80 0a | 00 01 | 01 <seq LE32> | 06 <len> <appId text>
        assertEquals(0x00, message[2].toInt() and 0xFF)
        assertEquals(0x01, message[3].toInt() and 0xFF)
        assertEquals(0x01, message[4].toInt() and 0xFF)
        assertArrayEquals(byteArrayOf(0x2A, 0, 0, 0), message.copyOfRange(5, 9))
        assertEquals(0x06, message[9].toInt() and 0xFF)
        assertEquals(2, message[10].toInt() and 0xFF)
        assertEquals("20", String(message, 11, 2))
    }

    @Test
    fun truncatesOnCodePointBoundary() {
        // Cyrillic is 2 bytes per char: 4 chars fit in 9 bytes, not 5.
        val cut = NotificationCodec.truncateUtf8("абвгд", 9)
        assertEquals("абвг", cut)
    }

    @Test
    fun parsesBandDeleteCommand() {
        // header 02, then param 1 with a 32-bit LE sequence.
        val command = NotificationCodec.parseBandCommand(hex("02012a000000"))
        assertEquals(NotificationCodec.BandCommand.Delete(42), command)
    }

    @Test
    fun parsesBandClearAll() {
        val command = NotificationCodec.parseBandCommand(hex("09"))
        assertEquals(NotificationCodec.BandCommand.ClearAll, command)
    }

    @Test
    fun deleteFromMobileLayout() {
        assertArrayEquals(
            hex("01012a000000"),
            NotificationCodec.deleteFromMobile(42),
        )
    }

    @Test
    fun rejectsBandResponse() {
        // bit 6 set means response, not a command
        assertNull(NotificationCodec.parseBandCommand(hex("4001")))
        assertFalse(false)
    }

    @Test
    fun parsesBandReplyFromFixedHeader() {
        // Fixed header 0A, sequence in param 1 (four bytes LE), text in param 10
        // with a one-byte length, as in the other agent-7 commands.
        val payload = hex("0a") + hex("01") + hex("2a000000") +
            hex("0a") + hex("02") + "OK".toByteArray()
        assertEquals(
            NotificationCodec.BandCommand.Reply(42, "OK"),
            NotificationCodec.parseBandCommand(payload),
        )
    }

    @Test
    fun parsesBandReplyFromVariableHeader() {
        // Variable header 8A (bit 7 set), count 3, then the same params with an
        // extra one in between; the count byte must not be read as a param id.
        val text = "Привет".toByteArray()
        val payload = hex("8a03") + hex("01") + hex("07000000") +
            hex("0f01") + hex("0a") + byteArrayOf(text.size.toByte()) + text
        assertEquals(
            NotificationCodec.BandCommand.Reply(7, "Привет"),
            NotificationCodec.parseBandCommand(payload),
        )
    }

    @Test
    fun replyToleratesParamsBeforeSequenceAndTrailingIds() {
        // Unknown ids before the sequence and after the text are skipped one
        // byte at a time, like the icon request parser does.
        val payload = hex("0a") + hex("0001") + hex("1000") +
            hex("01") + hex("01000000") +
            hex("0a") + hex("01") + "y".toByteArray() + hex("1301")
        assertEquals(
            NotificationCodec.BandCommand.Reply(1, "y"),
            NotificationCodec.parseBandCommand(payload),
        )
    }

    @Test
    fun replySequenceByteTenIsNotMistakenForText() {
        // Sequence 10 = 0a 00 00 00: a naive scan for id 10 would read the
        // first sequence byte as the text param and return an empty text.
        val payload = hex("0a") + hex("01") + hex("0a000000") +
            hex("0a") + hex("03") + "abc".toByteArray()
        assertEquals(
            NotificationCodec.BandCommand.Reply(10, "abc"),
            NotificationCodec.parseBandCommand(payload),
        )
    }

    @Test
    fun longReplyIsTruncatedOnCodePointBoundary() {
        // Cyrillic is two bytes per char; the band's limit is 100 bytes.
        val long = "я".repeat(notificationLimitChars() + 10)
        val bytes = long.toByteArray(Charsets.UTF_8)
        val payload = hex("0a") + hex("01") + hex("05000000") +
            hex("0a") + byteArrayOf(truncateLengthToByte(bytes.size)) + bytes
        val command = NotificationCodec.parseBandCommand(payload)
        assertTrue(command is NotificationCodec.BandCommand.Reply)
        val text = (command as NotificationCodec.BandCommand.Reply).text
        assertEquals(NotificationCodec.REPLY_MAX_BYTES, text.toByteArray(Charsets.UTF_8).size)
        assertEquals(NotificationCodec.REPLY_MAX_BYTES / 2, text.length)
        assertEquals(long.take(text.length), text)
    }

    @Test
    fun rejectsReplyWithoutSequenceOrText() {
        // Text but no sequence.
        assertNull(
            NotificationCodec.parseBandCommand(
                hex("0a") + hex("0a") + hex("02") + "hi".toByteArray(),
            ),
        )
        // Sequence but no text.
        assertNull(
            NotificationCodec.parseBandCommand(hex("0a") + hex("01") + hex("05000000")),
        )
        // Blank text is not a usable reply.
        assertNull(
            NotificationCodec.parseBandCommand(
                hex("0a") + hex("01") + hex("05000000") + hex("0a") + hex("01") + hex("20"),
            ),
        )
        // Text length runs past the payload.
        assertNull(
            NotificationCodec.parseBandCommand(
                hex("0a") + hex("01") + hex("05000000") + hex("0a") + hex("09") + hex("4142"),
            ),
        )
    }

    private fun notificationLimitChars(): Int = NotificationCodec.REPLY_MAX_BYTES / 2

    private fun truncateLengthToByte(length: Int): Byte = (length and 0xFF).toByte()

    @Test
    fun parsesIconRequestFromRealPayload() {
        // 03 | 09 0b APP_ICON_20 | 23 34  (id 3, url, size 52)
        val payload = hex("03090b") + "APP_ICON_20".toByteArray() + hex("2334")
        val request = NotificationCodec.parseIconRequest(payload)
        assertEquals("APP_ICON_20" to 52, request)
    }

    @Test
    fun iconRequestAndChunkAckDoNotShadowEachOther() {
        // The request must parse even though the ack branch is checked too.
        val request = hex("03090b") + "APP_ICON_20".toByteArray() + hex("2334")
        val ack = hex("3e09")
        assertFalse(NotificationCodec.isIconChunkAck(request))
        assertTrue(NotificationCodec.isIconChunkAck(ack))
        assertNull(NotificationCodec.parseIconRequest(ack))
    }

    @Test
    fun iconRequestToleratesUnknownParamsAndVariableHeader() {
        // Variable header 0x83 (format 1, request, id 3), count 4, then an
        // unknown param 1, size before the url, and a trailing unknown id.
        val payload = hex("8304") + hex("0101") + hex("2334") +
            hex("090a") + "APP_ICON_7".toByteArray() + hex("0c02")
        assertEquals("APP_ICON_7" to 52, NotificationCodec.parseIconRequest(payload))
    }

    @Test
    fun rejectsIconRequestWithoutKnownUrlOrSize() {
        assertNull(NotificationCodec.parseIconRequest(hex("03090b") + "OTHER_ICON".toByteArray()))
        // Size outside the band's advertised range of 16..112.
        val tooBig = hex("03090b") + "APP_ICON_20".toByteArray() + hex("2378")
        assertNull(NotificationCodec.parseIconRequest(tooBig))
        // Responses are ours, not requests.
        assertNull(NotificationCodec.parseIconRequest(hex("43090b") + "APP_ICON_20".toByteArray()))
    }

    @Test
    fun iconResponseLayout() {
        val raw = byteArrayOf(1, 2, 3, 4)
        val response = NotificationCodec.iconResponse("APP_ICON_20", raw, 52)
        val url = "APP_ICON_20".toByteArray()
        val expected = hex("4309") + byteArrayOf(url.size.toByte()) + url +
            hex("07") + hex("04000000") + raw + hex("23") + hex("34000000")
        assertArrayEquals(expected, response)
    }

    @Test
    fun iconChunkerSplitsInto974ByteChunksWithFlags() {
        // 52px RGBA is 10816 bytes; the response adds 22, so 10838 in total.
        val data = ByteArray(10838) { (it % 251).toByte() }
        val chunker = NotificationCodec.IconChunker()
        val chunks = requireNotNull(chunker.start(data))
        assertTrue(chunker.active)

        // 10838 = 11 * 974 + 124: eleven full chunks and a short last one.
        assertEquals(12, chunks.size)
        assertEquals(0x3F, chunks[0][0].toInt() and 0xFF)
        assertEquals(0, chunks[0][1].toInt() and 0x03) // first
        assertEquals(2, chunks.last()[1].toInt() and 0x03) // last
        assertEquals(974, chunks[0].size - 6)
        assertEquals(124, chunks.last().size - 6)
        chunks.forEachIndexed { index, chunk ->
            assertEquals(index, le32(chunk, 2))
            if (index in 1 until chunks.lastIndex) assertEquals(1, chunk[1].toInt() and 0x03)
        }
        // All chunks share one version.
        assertEquals(1, chunks.map { (it[1].toInt() and 0xFF) ushr 3 }.distinct().size)
        assertArrayEquals(data, chunks.flatMap { it.drop(6).toList() }.toByteArray())

        val version = (chunks[0][1].toInt() and 0xFF) ushr 3
        assertEquals(
            NotificationCodec.IconChunker.AckResult.Done,
            chunker.acknowledge(byteArrayOf(0x3E, ((version shl 3) or 1).toByte())),
        )
        assertFalse(chunker.active)
    }

    @Test
    fun iconChunkerIgnoresStaleAckAndReportsFailure() {
        val data = ByteArray(2000) { it.toByte() }
        val chunker = NotificationCodec.IconChunker()
        val chunks = requireNotNull(chunker.start(data))
        val version = (chunks[0][1].toInt() and 0xFF) ushr 3
        // Stale version is ignored and keeps the job alive.
        val stale = byteArrayOf(0x3E, (((version + 1) and 0x1F) shl 3 or 1).toByte())
        assertEquals(NotificationCodec.IconChunker.AckResult.Ignored, chunker.acknowledge(stale))
        assertTrue(chunker.active)
        // A zero result is a rejection from the band.
        val rejected = chunker.acknowledge(byteArrayOf(0x3E, ((version shl 3) or 0).toByte()))
        assertEquals(NotificationCodec.IconChunker.AckResult.Failed(0), rejected)
        assertFalse(chunker.active)
    }

    @Test
    fun iconChunkerTimesOutAndStartsOneJobAtATime() {
        val chunker = NotificationCodec.IconChunker()
        assertNull(chunker.start(ByteArray(100))) // fits in one packet
        requireNotNull(chunker.start(ByteArray(5000)))
        assertNull(chunker.start(ByteArray(5000))) // one job at a time
        assertTrue(chunker.timeout())
        assertFalse(chunker.active)
        assertFalse(chunker.timeout())
        requireNotNull(chunker.start(ByteArray(5000))) // new job after the timeout
    }

    @Test
    fun monoIconTravelsInlineInParamSeven() {
        val icon = byteArrayOf(0x55, 0x0A)
        val message = NotificationCodec.buildNotification(
            appId = 20,
            NotificationCodec.Incoming(
                sequence = 1,
                title = "T",
                body = "B",
                appName = "A",
                packageName = "io.test",
                whenMillis = 0,
                iconUrl = "APP_ICON_20",
                iconBinary = icon,
            ),
        )
        // Two extra params over the base ten: the url and the inline icon.
        assertEquals(12, message[1].toInt() and 0xFF)
        val marker = indexOf(message, byteArrayOf(7, 2, 0, 0, 0, 0x55, 0x0A))
        assertTrue(marker >= 0)
        // Param 7 comes before the announced url (param 9).
        val url = indexOf(message, byteArrayOf(9, 11) + "APP_ICON_20".toByteArray())
        assertTrue(marker < url)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
