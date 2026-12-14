package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationIconsTest {

    /** ARGB helper: [a] alpha, [r] red, [g] green, [b] blue. */
    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun encodesMonoOneBitPerPixelRowsPadded() {
        // 2x2: opaque at (0,0) and (1,1), transparent elsewhere.
        val pixels = intArrayOf(
            argb(255, 0, 0, 0), argb(0, 0, 0, 0),
            argb(0, 0, 0, 0), argb(255, 0, 0, 0),
        )
        val mono = NotificationIcons.encode(pixels, 2, NotificationIcons.MONO)
        // Row 0: bit 7 -> 0x80. Row 1: x=1 -> bit 6 -> 0x40.
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x40), mono)
        assertEquals(2, mono?.size)
    }

    @Test
    fun encodesRgb565LowByteFirst() {
        // Pure red 0xF800, pure green 0x07E0, pure blue 0x001F.
        val pixels = intArrayOf(
            argb(255, 255, 0, 0), argb(255, 0, 255, 0), argb(255, 0, 0, 255),
            argb(255, 0, 0, 0),
        )
        val rgb = NotificationIcons.encode(pixels, 2, NotificationIcons.RGB565)
        assertArrayEquals(
            byteArrayOf(0x00, 0xF8.toByte(), 0xE0.toByte(), 0x07, 0x1F, 0x00, 0x00, 0x00),
            rgb,
        )
    }

    @Test
    fun encodesRgba8888WithInvertedAlpha() {
        // 2x2: opaque white, half-transparent black, red, green.
        val pixels = intArrayOf(
            argb(255, 255, 255, 255), argb(128, 0, 0, 0),
            argb(255, 255, 0, 0), argb(255, 0, 255, 0),
        )
        val rgba = NotificationIcons.encode(pixels, 2, NotificationIcons.RGBA8888)
        assertArrayEquals(
            byteArrayOf(
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, // alpha 255 -> 0
                0x00, 0x00, 0x00, 0x7F, // alpha 128 -> 127
                0xFF.toByte(), 0x00, 0x00, 0x00,
                0x00, 0xFF.toByte(), 0x00, 0x00,
            ),
            rgba,
        )
    }

    @Test
    fun encodesRgb565WithAlphaMask() {
        // 2x2: opaque red, transparent green, opaque blue, transparent black.
        val pixels = intArrayOf(
            argb(255, 255, 0, 0), argb(0, 0, 255, 0),
            argb(255, 0, 0, 255), argb(0, 0, 0, 0),
        )
        val masked = NotificationIcons.encode(pixels, 2, NotificationIcons.RGB565_MASK)
        // Mask byte (0 opaque, 0xFF transparent), then RGB565 high byte first.
        assertArrayEquals(
            byteArrayOf(
                0x00, 0xF8.toByte(), 0x00,
                0xFF.toByte(), 0x07, 0xE0.toByte(),
                0x00, 0x00, 0x1F,
                0xFF.toByte(), 0x00, 0x00,
            ),
            masked,
        )
    }

    @Test
    fun encodedSizeMatchesEncoders() {
        val pixels = IntArray(52 * 52) { argb(255, it and 0xFF, 0, 0) }
        assertEquals(52 * 7, NotificationIcons.encodedSize(52, NotificationIcons.MONO))
        assertEquals(52 * 52 * 4, NotificationIcons.encodedSize(52, NotificationIcons.RGBA8888))
        NotificationIcons.supportedFormats.forEach { format ->
            assertEquals(
                NotificationIcons.encodedSize(52, format),
                NotificationIcons.encode(pixels, 52, format)?.size,
            )
        }
    }

    @Test
    fun rejectsUnknownFormatAndWrongPixelCount() {
        val pixels = IntArray(4)
        assertNull(NotificationIcons.encode(pixels, 2, 4))
        assertEquals(-1, NotificationIcons.encodedSize(2, 4))
        assertNull(NotificationIcons.encode(IntArray(3), 2, NotificationIcons.RGBA8888))
        assertNull(NotificationIcons.encode(pixels, 0, NotificationIcons.RGBA8888))
    }
}
