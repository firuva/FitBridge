package dev.fitbridge.session

/**
 * Ordering and quick-reply codecs for the band's menu structure.
 *
 * The band keeps three ordered lists that the phone can read and rewrite:
 * home widgets (service 15), the quick panel (service 19) and the app
 * drawer (service 24). Each is a list of numeric ids with a one-based
 * position. Quick replies (service 18) are up to 20 short canned texts.
 */
object OrderCodecs {

    /** One entry of an ordered list: item id and its one-based position. */
    data class Item(val id: Int, val order: Int)

    // ---- Home widgets (service 15) ----

    val WIDGET_NAMES = mapOf(
        1 to "Будильник", 2 to "Погода", 3 to "Календарь", 4 to "Таймер",
        5 to "Мировое время", 6 to "Музыка", 7 to "Прогноз погоды", 8 to "События",
        9 to "Батарея", 20 to "Шаги", 21 to "Тренировки", 22 to "Стресс",
        23 to "Активность", 24 to "Цикл", 25 to "Пульс", 26 to "Вода",
        27 to "Еда", 28 to "Сон", 29 to "Здоровье", 30 to "Кислород", 31 to "Together",
    )

    /** Fixed request id 0: read the widget order. */
    fun widgetsRequest(): ByteArray = byteArrayOf(0x00)

    /**
     * Rewrites the widget order (fixed request id 1):
     * `01 <count> (03 <id> 02 <order>)...` in order.
     */
    fun widgetsSet(items: List<Item>): ByteArray = orderedSet(items)

    fun parseWidgets(payload: ByteArray): List<Item>? =
        parseOrdered(payload, responseId = 0, totalParam = 1, itemParam = 3, orderParam = 2)

    // ---- Quick panel (service 19) ----

    val QUICK_PANEL_NAMES = mapOf(
        1 to "Постоянный экран", 2 to "Яркость", 3 to "Не беспокоить",
        4 to "Найти телефон", 5 to "Звук / вибрация", 6 to "Блокировка воды",
        10 to "Режим сна", 13 to "Питание", 14 to "Настройки",
        15 to "Фонарик", 16 to "Режим театра", 17 to "Авиарежим",
    )

    fun quickPanelRequest(): ByteArray = byteArrayOf(0x00)

    fun quickPanelSet(items: List<Item>): ByteArray = orderedSet(items)

    fun parseQuickPanel(payload: ByteArray): List<Item>? =
        parseOrdered(payload, responseId = 0, totalParam = 1, itemParam = 3, orderParam = 2)

    // ---- App drawer (service 24) ----

    val APP_NAMES = mapOf(
        1 to "Таймер", 2 to "Мультимедиа", 3 to "Найти телефон", 4 to "Погода",
        5 to "Календарь", 6 to "Камера", 7 to "Будильник", 8 to "Секундомер",
        9 to "Мировое время", 12 to "Калькулятор",
    )

    fun appsRequest(): ByteArray = byteArrayOf(0x00)

    /**
     * Rewrites the app order (fixed request id 1): param 2 = version 1,
     * param 3 = count, then `00 <id> 01 <order>` pairs with one-based order.
     */
    fun appsSet(appIds: List<Int>): ByteArray {
        val out = mutableListOf<Byte>(0x01)
        out.add(2); out.add(1)
        out.add(3); out.add(appIds.size.toByte())
        appIds.forEachIndexed { index, id ->
            out.add(0); out.add(id.toByte())
            out.add(1); out.add((index + 1).toByte())
        }
        return out.toByteArray()
    }

    fun parseApps(payload: ByteArray): List<Item>? =
        parseOrdered(payload, responseId = 0, totalParam = 3, itemParam = 0, orderParam = 1)

    // ---- Quick replies (service 18) ----

    /** Fixed request id 0: `00 00 <count> (01 <len> <text>)...`, at most 20 texts. */
    fun quickMessagesSet(messages: List<String>): ByteArray {
        val texts = messages.take(20)
        val out = mutableListOf<Byte>(0x00)
        out.add(0); out.add(texts.size.toByte())
        texts.forEach { text ->
            val bytes = text.toByteArray(Charsets.UTF_8).take(120).toByteArray()
            out.add(1); out.add(bytes.size.toByte())
            bytes.forEach { out.add(it) }
        }
        return out.toByteArray()
    }

    /** Fixed request id 2, param 3: enable or disable quick replies. */
    fun quickMessagesEnabled(enabled: Boolean): ByteArray =
        byteArrayOf(0x02, 0x03, if (enabled) 1 else 0)

    /** Response to id 0: `C0 <count> (01 <len> <text>)...`. */
    fun parseQuickMessages(payload: ByteArray): List<String>? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if (header and 0x40 == 0 || (header and 0x3F) != 0) return null
        var i = 1
        var count: Int? = null
        val out = mutableListOf<String>()
        while (i < payload.size) {
            when (payload[i].toInt() and 0xFF) {
                0 -> {
                    i++
                    if (i < payload.size) count = payload[i].toInt() and 0xFF
                    i++
                }
                1 -> {
                    i++
                    if (i >= payload.size) return out.takeIf { it.isNotEmpty() }
                    val length = payload[i].toInt() and 0xFF
                    i++
                    if (i + length > payload.size) return out.takeIf { it.isNotEmpty() }
                    out += String(payload, i, length, Charsets.UTF_8)
                    i += length
                }
                else -> return out.takeIf { it.isNotEmpty() }
            }
        }
        return count?.let { out.take(it) } ?: out
    }

    // ---- Shared helpers ----

    private fun orderedSet(items: List<Item>): ByteArray {
        val out = mutableListOf<Byte>(0x01)
        out.add(1); out.add(items.size.toByte())
        items.sortedBy { it.order }.forEach { item ->
            out.add(3); out.add(item.id.toByte())
            out.add(2); out.add(item.order.toByte())
        }
        return out.toByteArray()
    }

    /**
     * Decodes an ordered-list reply. The band is inconsistent about the
     * direction bit (some lists answer as requests), so only the id matters.
     * Pairs are `id value`; positions are one-based.
     */
    private fun parseOrdered(
        payload: ByteArray,
        responseId: Int,
        totalParam: Int,
        itemParam: Int,
        orderParam: Int,
    ): List<Item>? {
        if (payload.isEmpty()) return null
        if ((payload[0].toInt() and 0x3F) != responseId) return null
        var expected: Int? = null
        var pendingId: Int? = null
        val out = mutableListOf<Item>()
        var i = 1
        while (i + 1 < payload.size) {
            val id = payload[i].toInt() and 0xFF
            val value = payload[i + 1].toInt() and 0xFF
            when (id) {
                totalParam -> expected = value
                itemParam -> pendingId = value
                orderParam -> pendingId?.let { out += Item(it, value); pendingId = null }
            }
            i += 2
        }
        if (out.isEmpty()) return null
        val sorted = out.sortedBy { it.order }
        return expected?.let { sorted.take(it) } ?: sorted
    }
}
