package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrderCodecsTest {

    private fun hex(s: String): ByteArray =
        s.filterNot { it.isWhitespace() }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesWidgetOrder() {
        // Response id 0, total 3, then `03 <id> 02 <order>` pairs.
        val items = OrderCodecs.parseWidgets(
            hex("400103" + "0302 0201" + "0303 0202" + "0301 0203"),
        )
        assertEquals(
            listOf(OrderCodecs.Item(2, 1), OrderCodecs.Item(3, 2), OrderCodecs.Item(1, 3)),
            items,
        )
    }

    @Test
    fun parsesAppsOrderWithRequestHeader() {
        // The band answers the app list with a request-direction header (0x00).
        val items = OrderCodecs.parseApps(hex("000302" + "0001 0101" + "0002 0102"))
        assertEquals(listOf(OrderCodecs.Item(1, 1), OrderCodecs.Item(2, 2)), items)
    }

    @Test
    fun widgetSetLayout() {
        assertArrayEquals(
            hex("010102" + "0301 0201" + "0302 0202"),
            OrderCodecs.widgetsSet(
                listOf(OrderCodecs.Item(2, 2), OrderCodecs.Item(1, 1)),
            ),
        )
    }

    @Test
    fun appsSetUsesOneBasedOrder() {
        assertArrayEquals(
            hex("01 0201 0302 0001 0101 0002 0102".replace(" ", "")),
            OrderCodecs.appsSet(listOf(1, 2)),
        )
    }

    @Test
    fun quickMessagesRoundTrip() {
        val encoded = OrderCodecs.quickMessagesSet(listOf("Привет", "Ок"))
        assertEquals(0x00, encoded[0].toInt() and 0xFF)
        assertEquals(0, encoded[1].toInt() and 0xFF)
        assertEquals(2, encoded[2].toInt() and 0xFF)
        // The response header flips the direction bit.
        val response = byteArrayOf((encoded[0].toInt() or 0x40).toByte()) +
            encoded.copyOfRange(1, encoded.size)
        assertEquals(listOf("Привет", "Ок"), OrderCodecs.parseQuickMessages(response))
    }

    @Test
    fun quickMessagesRejectNonReply() {
        assertNull(OrderCodecs.parseQuickMessages(hex("0101")))
    }

    @Test
    fun rejectsUnknownMessageId() {
        assertNull(OrderCodecs.parseWidgets(hex("40020101")))
    }
}
