package dev.fitbridge.session

/**
 * Encodes a launcher icon into the raw bitmap formats the band advertises in
 * its notification capability (param 5).
 *
 * Pixels are ARGB ints in row-major order, so this stays platform-free and
 * unit-testable; the caller scales the drawable to [size] x [size] first.
 *
 * Formats:
 * - 1: 1 bit per pixel monochrome, rows padded to whole bytes, MSB first.
 * - 2: RGB565, two bytes per pixel, low byte first.
 * - 3: RGBA8888, with the alpha channel stored inverted (255 - alpha).
 * - 5: RGB565 plus an alpha mask byte (0 = opaque, 0xFF = transparent).
 */
object NotificationIcons {

    const val MONO = 1
    const val RGB565 = 2
    const val RGBA8888 = 3
    const val RGB565_MASK = 5

    val supportedFormats = listOf(MONO, RGB565, RGBA8888, RGB565_MASK)

    /** Bytes [encode] produces for a square icon, or -1 for a bad size/format. */
    fun encodedSize(size: Int, format: Int): Int {
        if (size <= 0) return -1
        return when (format) {
            MONO -> size * ((size + 7) / 8)
            RGB565 -> size * size * 2
            RGBA8888 -> size * size * 4
            RGB565_MASK -> size * size * 3
            else -> -1
        }
    }

    /**
     * Encodes [pixels] (length size*size, 0xAARRGGBB) in [format].
     * Returns null when the format is unknown or the buffer is the wrong size.
     */
    fun encode(pixels: IntArray, size: Int, format: Int): ByteArray? {
        if (pixels.size != size * size) return null
        val outSize = encodedSize(size, format)
        if (outSize < 0) return null

        if (format == MONO) {
            val rowBytes = (size + 7) / 8
            val out = ByteArray(outSize)
            for (y in 0 until size) for (x in 0 until size) {
                val alpha = pixels[y * size + x] ushr 24 and 0xFF
                if (alpha > 128) {
                    val offset = y * rowBytes + x / 8
                    out[offset] = (out[offset].toInt() or (1 shl (7 - x % 8))).toByte()
                }
            }
            return out
        }

        val out = ByteArray(outSize)
        var index = 0
        for (pixel in pixels) {
            val alpha = pixel ushr 24 and 0xFF
            val red = pixel ushr 16 and 0xFF
            val green = pixel ushr 8 and 0xFF
            val blue = pixel and 0xFF
            when (format) {
                RGB565 -> {
                    val value = ((red and 0xF8) shl 8) or ((green and 0xFC) shl 3) or (blue ushr 3)
                    out[index++] = value.toByte()
                    out[index++] = (value ushr 8).toByte()
                }
                RGBA8888 -> {
                    out[index++] = red.toByte()
                    out[index++] = green.toByte()
                    out[index++] = blue.toByte()
                    // The band reads this byte as transparency, not opacity.
                    out[index++] = (255 - alpha).toByte()
                }
                RGB565_MASK -> {
                    out[index++] = if (alpha > 127) 0 else 0xFF.toByte()
                    out[index++] = ((red and 0xF8) or (green ushr 5)).toByte()
                    out[index++] = (((green shl 3) and 0xE0) or (blue ushr 3)).toByte()
                }
            }
        }
        return out
    }
}
