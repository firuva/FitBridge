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
}
