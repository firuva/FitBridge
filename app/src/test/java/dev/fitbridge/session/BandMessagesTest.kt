package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.util.TimeZone

class BandMessagesTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun initSettingsMatchesPublishedVector() {
        // 2023-11-14 22:13:20Z, Moscow (+3h), locale 57, 24-hour clock.
        val message = BandMessages.initSettings(
            nowMillis = 1_700_000_000_000L,
            locale = 57,
            timeZone = TimeZone.getTimeZone("Europe/Moscow"),
            is24Hour = true,
        )
        assertArrayEquals(
            hex("830139000200030a313730303030303030300400302a0501"),
            message,
        )
    }
}
