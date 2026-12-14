package dev.fitbridge.protocol

import dev.fitbridge.protocol.SaMessages.ParamSize
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SaMessagesTest {

    @Test
    fun buildsBatteryRequest() {
        val message = SaMessages.builder(SaMessages.variableRequest(2)).build()
        assertArrayEquals(byteArrayOf(0x82.toByte(), 0), message)
    }

    @Test
    fun decodesBatteryReply() {
        // 42 05 3a 06 00  = 58 %, not charging
        val reply = byteArrayOf(0x42, 0x05, 0x3a, 0x06, 0x00)
        val params = SaMessages.decode(
            reply,
            mapOf(5 to ParamSize.One, 6 to ParamSize.One),
        )
        assertEquals(2, params.size)
        assertEquals(58, params.first { it.id == 5 }.asByte())
        assertEquals(0, params.first { it.id == 6 }.asByte())
    }

    @Test
    fun encodesStringParam() {
        val message = SaMessages.builder(SaMessages.variableRequest(13))
            .string(6, "app")
            .int(1, 0x01020304)
            .build()
        // header, count=2, id=6 len=3 "app", id=1 value LE
        assertArrayEquals(
            byteArrayOf(
                0x8d.toByte(), 2,
                6, 3, 'a'.code.toByte(), 'p'.code.toByte(), 'p'.code.toByte(),
                1, 4, 3, 2, 1,
            ),
            message,
        )
    }
}
