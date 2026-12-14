package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthChunkReceiverTest {

    private fun chunk(flag: Int, number: Int, data: ByteArray): ByteArray =
        byteArrayOf(
            0x3F, (0x08 or flag).toByte(), number.toByte(), 0, 0, 0,
        ) + data

    @Test
    fun reassemblesThreeChunks() {
        var result: ByteArray? = null
        val receiver = HealthChunkReceiver { result = it }

        assertNull(receiver.push(chunk(0, 0, byteArrayOf(1, 2))))
        assertNull(receiver.push(chunk(1, 1, byteArrayOf(3, 4))))
        val ack = receiver.push(chunk(2, 2, byteArrayOf(5)))

        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), result)
        assertArrayEquals(byteArrayOf(0x3E, 0x09, 3, 0, 0, 0), ack)
    }

    @Test
    fun nacksOutOfOrderChunk() {
        val receiver = HealthChunkReceiver {}
        receiver.push(chunk(0, 0, byteArrayOf(1)))
        val ack = receiver.push(chunk(1, 5, byteArrayOf(2)))
        assertEquals(0x08, ack?.get(1)?.toInt())
    }

    @Test
    fun ignoresDuplicateChunk() {
        var result: ByteArray? = null
        val receiver = HealthChunkReceiver { result = it }
        receiver.push(chunk(0, 0, byteArrayOf(1)))
        assertNull(receiver.push(chunk(1, 1, byteArrayOf(2))))
        // Duplicate of chunk 1 with identical content is dropped.
        assertNull(receiver.push(chunk(1, 1, byteArrayOf(2))))
        receiver.push(chunk(2, 2, byteArrayOf(3)))
        assertArrayEquals(byteArrayOf(1, 2, 3), result)
    }

    @Test
    fun restartOnNewFirstChunk() {
        var result: ByteArray? = null
        val receiver = HealthChunkReceiver { result = it }
        receiver.push(chunk(0, 0, byteArrayOf(9, 9)))
        receiver.push(chunk(0, 0, byteArrayOf(7)))
        receiver.push(chunk(2, 1, byteArrayOf(8)))
        assertArrayEquals(byteArrayOf(7, 8), result)
        assertTrue(receiver.isChunk(byteArrayOf(0x3F)))
    }
}
