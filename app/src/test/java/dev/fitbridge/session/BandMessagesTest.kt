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

    @Test
    fun fullSettingsMatchesCapturedAza3Vector() {
        // 22 entries captured from firmware AZA3.
        val payload = hex(
            "601600000100020003010401050100060100070a08010900" +
                "0a010b000c000d010e3c000f1400100000110100120000" +
                "130114001501",
        )
        val settings = BandMessages.parseFullSettings(payload)!!
        org.junit.Assert.assertEquals(10, settings.brightness)
        org.junit.Assert.assertEquals(1, settings.autoBrightness)
        org.junit.Assert.assertEquals(0, settings.alwaysOnDisplay)
        org.junit.Assert.assertEquals(1, settings.raiseToWake)
        org.junit.Assert.assertEquals(0, settings.touchToWake)
        org.junit.Assert.assertEquals(60, settings.timeoutSeconds)
        org.junit.Assert.assertEquals(1, settings.doublePress)
        org.junit.Assert.assertEquals(0, settings.statusIndicator)
        org.junit.Assert.assertEquals(0, settings.wristRight)
        org.junit.Assert.assertEquals(1, settings.buttonRight)
    }

    @Test
    fun parsesCurrentFace() {
        val face = BandMessages.parseCurrentFace(hex("4204161d03"))
        org.junit.Assert.assertEquals(BandMessages.FaceId(22, 3), face)
        org.junit.Assert.assertNull(BandMessages.parseCurrentFace(hex("420516")))
    }

    @Test
    fun selectFaceLayout() {
        assertArrayEquals(
            hex("0304161d03"),
            BandMessages.selectFace(BandMessages.FaceId(22, 3)),
        )
    }

    @Test
    fun parsesInstalledFaceList() {
        // `41 03 <count>` then per face `18 <fields>` with WF_ID 4, STYLE_ID 8,
        // current flag 11 and a length-prefixed name (6).
        val payload = hex(
            "410303" +
                "1804041608030b010606416e616c6f67" +
                "1803040508000b00" +
                "1804040708020b0006074469676974616c",
        )
        val faces = BandMessages.parseFaceList(payload)!!
        org.junit.Assert.assertEquals(
            listOf(
                BandMessages.FaceInfo(22, 3, current = true, name = "Analog"),
                BandMessages.FaceInfo(5, 0, current = false, name = null),
                BandMessages.FaceInfo(7, 2, current = false, name = "Digital"),
            ),
            faces,
        )
    }

    @Test
    fun switchFaceLayout() {
        assertArrayEquals(hex("0304161d03"), BandMessages.switchFace(22, 3))
    }

    @Test
    fun rejectsUnrelatedMessagesInFaceList() {
        // Current-face reply, not the installed list.
        org.junit.Assert.assertNull(BandMessages.parseFaceList(hex("4204161d03")))
        // Request header instead of a response.
        org.junit.Assert.assertNull(BandMessages.parseFaceList(hex("0103031804040508000b00")))
        // Truncated entry.
        org.junit.Assert.assertNull(BandMessages.parseFaceList(hex("4103011804")))
        // Trailing garbage after the last entry.
        org.junit.Assert.assertNull(
            BandMessages.parseFaceList(hex("4103011803040508000b00ff")),
        )
    }
}
