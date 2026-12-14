package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages

/**
 * Weather agent (SAP service 5): the band asks to add the current location or
 * to refresh the forecast, and the phone answers with one WEATHER_INFO packet.
 *
 * Wire layout notes:
 * - the header byte is `format<<7 | type<<6 | messageId`;
 * - request 0 = add current location, request 1 with param 0 = 1 = refresh;
 * - the response header is 0xC1 (variable format, response, message id 1);
 * - the weather packet is the exception to the usual count byte: its
 *   parameter count is a 16-bit big-endian value after the header (the
 *   project-wide [SaMessages] builder writes a single byte);
 * - integers are little-endian (short = 2 bytes, int = 4 bytes), strings are
 *   `id`, one-byte length, UTF-8.
 */
object WeatherMessages {

    /** SAP service id for weather traffic. */
    const val SERVICE = 5

    /** Largest weather packet the band's screen accepts. */
    const val MAX_PACKET = 980

    /** The band's forecast screen shows at most this many hourly entries. */
    const val MAX_HOURLY = 24

    /** The band's forecast screen shows at most this many daily entries. */
    const val MAX_DAILY = 6

    /** Response header: variable format, response type, message id 1. */
    private const val RESPONSE_HEADER = 0xC1

    /** Longest text value sent in one parameter. */
    private const val MAX_TEXT_BYTES = 80

    private const val REQUEST_ADD_LOCATION = 0
    private const val REQUEST_REFRESH = 1

    /** Param id the band sets to 1 when it wants a refresh. */
    private const val PARAM_REFRESH = 0

    /** What the band is asking for on service 5. */
    sealed interface Request {
        /** Request 0: use the phone's current location. */
        data object AddLocation : Request

        /** Request 1, param 0 = 1: re-send the forecast. */
        data object Refresh : Request
    }

    /**
     * Condition icons understood by the band's weather screen. These are
     * Samsung WXCode indices, not WMO codes. Unknown codes fall back to
     * [CLOUDY].
     */
    enum class Condition(val code: Int) {
        CLEAR(0),
        PARTLY_CLOUDY(1),
        CLOUDY(2),
        FOG(3),
        RAIN(5),
        THUNDERSTORM(8),
        SNOW(13),
        SLEET(16),
        HEAVY_RAIN(21);

        companion object {
            private val byCode = entries.associateBy { it.code }

            fun from(code: Int): Condition = byCode[code] ?: CLOUDY
        }
    }

    /** Current conditions (params 6..29). */
    data class Current(
        val temperatureC: Int,
        val condition: Condition,
        val highC: Int = temperatureC,
        val lowC: Int = temperatureC,
        val feelsLikeC: Int = temperatureC,
        val isDay: Boolean = true,
        val city: String = "",
        val region: String = "",
        val country: String = "",
        val timezone: String = "",
        val yesterdayHighC: Int = 0,
        val yesterdayLowC: Int = 0,
        val sunriseEpochSec: Long = 0,
        val sunsetEpochSec: Long = 0,
        val updatedEpochSec: Long = 0,
    )

    /** One hourly entry (params 30..35). */
    data class Hourly(
        val epochSec: Long,
        val temperatureC: Int,
        val condition: Condition,
        val precipitationPercent: Int = 0,
        val isDay: Boolean = true,
    )

    /** One daily entry (params 37..43). */
    data class Daily(
        val epochSec: Long,
        val highC: Int,
        val lowC: Int,
        val condition: Condition,
    )

    /** Air quality (params 44..49); only the AQI is modelled, the rest are 0. */
    data class AirQuality(val aqi: Int)

    /** Everything the weather packet carries. */
    data class Forecast(
        val current: Current,
        val hourly: List<Hourly> = emptyList(),
        val daily: List<Daily> = emptyList(),
        val airQuality: AirQuality? = null,
        val uvIndex: Int = 0,
        val uvText: String = "",
        val windKmh: Int = 0,
        val windText: String = "",
        val humidityPercent: Int = 0,
    )

    /**
     * Decodes a band request payload, or null for responses, unknown ids and
     * a refresh request that does not carry param 0 = 1.
     */
    fun parseRequest(payload: ByteArray): Request? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if (SaMessages.isResponse(header)) return null
        return when (SaMessages.messageId(header)) {
            REQUEST_ADD_LOCATION -> Request.AddLocation
            REQUEST_REFRESH -> if (refreshRequested(payload, header)) Request.Refresh else null
            else -> null
        }
    }

    /**
     * Encodes the WEATHER_INFO response: header 0xC1, the parameter count,
     * current conditions, hourly and daily entries, air quality, UV, wind and
     * humidity. Lists are capped to what the band can display.
     */
    fun weatherResponse(forecast: Forecast): ByteArray {
        val packet = Packet()
        packet.one(8, 0) // TWC-compatible condition indices
        packet.one(6, 0) // temperature unit: Celsius
        packet.one(9, 0) // no Samsung location prompt
        packet.one(10, 1) // location enabled
        packet.one(7, 1) // refresh duration
        packet.one(11, 1) // one city
        packet.one(12, 0) // city index
        packet.one(18, 1) // selected/current city
        packet.text(13, forecast.current.city)
        packet.text(14, forecast.current.region)
        packet.text(15, forecast.current.country)
        packet.one(16, forecast.current.condition.code)
        packet.dword(19, forecast.current.updatedEpochSec)
        packet.word(20, forecast.current.temperatureC)
        packet.word(21, forecast.current.highC)
        packet.word(22, forecast.current.lowC)
        packet.word(23, forecast.current.feelsLikeC)
        packet.word(24, forecast.current.yesterdayHighC)
        packet.word(25, forecast.current.yesterdayLowC)
        packet.dword(26, forecast.current.sunriseEpochSec)
        packet.dword(27, forecast.current.sunsetEpochSec)
        packet.text(28, forecast.current.timezone)
        packet.one(17, if (forecast.current.isDay) 1 else 0)

        val hours = forecast.hourly.take(MAX_HOURLY)
        packet.one(29, hours.size)
        hours.forEachIndexed { index, hour ->
            packet.one(30, index)
            packet.one(34, if (hour.isDay) 1 else 0)
            packet.dword(31, hour.epochSec)
            packet.one(32, hour.condition.code)
            packet.word(33, hour.temperatureC)
            packet.one(35, hour.precipitationPercent.coerceIn(0, 100))
        }

        val days = forecast.daily.take(MAX_DAILY)
        packet.one(36, days.size)
        days.forEachIndexed { index, day ->
            packet.one(37, index)
            packet.dword(38, day.epochSec)
            packet.one(39, day.condition.code)
            packet.one(40, day.condition.code)
            packet.one(41, day.condition.code)
            packet.word(42, day.highC)
            packet.word(43, day.lowC)
        }

        packet.word(44, forecast.airQuality?.aqi ?: 0)
        for (id in 45..49) packet.word(id, 0)
        packet.word(50, forecast.uvIndex)
        packet.text(51, forecast.uvText)
        packet.word(52, forecast.windKmh)
        packet.text(53, forecast.windText)
        packet.word(54, forecast.humidityPercent.coerceIn(0, 100))
        return packet.build()
    }

    /** Reads id/value pairs after the header and looks for param 0 = 1. */
    private fun refreshRequested(payload: ByteArray, header: Int): Boolean {
        var i = if (header and 0x80 != 0) 2 else 1
        while (i + 1 < payload.size) {
            val id = payload[i].toInt() and 0xFF
            val value = payload[i + 1].toInt() and 0xFF
            if (id == PARAM_REFRESH) return value == 1
            i += 2
        }
        return false
    }

    /**
     * WEATHER_INFO packet writer. Unlike other SAP messages the weather
     * parameter count is 16-bit big-endian, so this does not use
     * [SaMessages.Builder].
     */
    private class Packet {
        private val out = ArrayList<Byte>()
        private var count = 0

        init {
            out.add(RESPONSE_HEADER.toByte())
            out.add(0) // count high byte, filled in build()
            out.add(0) // count low byte
        }

        fun one(id: Int, value: Int) {
            out.add(id.toByte())
            out.add(value.toByte())
            count++
        }

        fun word(id: Int, value: Int) {
            out.add(id.toByte())
            out.add(value.toByte())
            out.add((value shr 8).toByte())
            count++
        }

        fun dword(id: Int, value: Long) {
            out.add(id.toByte())
            for (shift in 0..24 step 8) out.add((value shr shift).toByte())
            count++
        }

        fun text(id: Int, value: String) {
            val raw = utf8(value)
            out.add(id.toByte())
            out.add(raw.size.toByte())
            raw.forEach { out.add(it) }
            count++
        }

        fun build(): ByteArray {
            require(count <= 0xFFFF) { "too many weather params: $count" }
            out[1] = ((count shr 8) and 0xFF).toByte()
            out[2] = (count and 0xFF).toByte()
            require(out.size <= MAX_PACKET) { "weather packet too large: ${out.size}" }
            return out.toByteArray()
        }
    }

    /** UTF-8 bytes cut on a code-point boundary so a length prefix never splits a char. */
    private fun utf8(value: String, maxBytes: Int = MAX_TEXT_BYTES): ByteArray {
        val raw = value.toByteArray(Charsets.UTF_8)
        if (raw.size <= maxBytes) return raw
        val out = StringBuilder()
        var used = 0
        for (codePoint in value.codePoints()) {
            val text = String(Character.toChars(codePoint))
            val size = text.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            out.append(text)
            used += size
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }
}
