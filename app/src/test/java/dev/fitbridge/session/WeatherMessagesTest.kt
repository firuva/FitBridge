package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherMessagesTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun count(message: ByteArray): Int =
        ((message[1].toInt() and 0xFF) shl 8) or (message[2].toInt() and 0xFF)

    private fun assertContains(message: ByteArray, needle: ByteArray) {
        assertTrue(
            "expected ${needle.toHex()} in ${message.toHex()}",
            (0..message.size - needle.size).any { start ->
                needle.indices.all { message[start + it] == needle[it] }
            },
        )
    }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    // ---- Request parsing ----

    @Test
    fun parsesAddLocationRequest() {
        // Fixed request id 0, no params.
        assertEquals(WeatherMessages.Request.AddLocation, WeatherMessages.parseRequest(byteArrayOf(0)))
        // Variable format: header 0x80, count 0.
        assertEquals(WeatherMessages.Request.AddLocation, WeatherMessages.parseRequest(hex("80 00")))
    }

    @Test
    fun parsesRefreshRequest() {
        // Request 1, param 0 = 1 asks for a refresh.
        assertEquals(WeatherMessages.Request.Refresh, WeatherMessages.parseRequest(hex("01 00 01")))
        // Param 0 = 0 is not a refresh.
        assertNull(WeatherMessages.parseRequest(hex("01 00 00")))
        // Request 1 without params cannot be a refresh either.
        assertNull(WeatherMessages.parseRequest(byteArrayOf(1)))
        // Responses are the phone's own traffic, not requests.
        assertNull(WeatherMessages.parseRequest(hex("C1 00 00")))
        assertNull(WeatherMessages.parseRequest(ByteArray(0)))
    }

    // ---- Response encoding ----

    @Test
    fun encodesMinimalWeatherResponse() {
        val message = WeatherMessages.weatherResponse(
            WeatherMessages.Forecast(WeatherMessages.Current(temperatureC = 20, condition = WeatherMessages.Condition.CLEAR)),
        )
        // 0xC1 = variable response id 1, then a 16-bit big-endian count (36).
        // Current conditions 8..28, hourly count 29, daily count 36,
        // air quality 44..49, UV 50..51, wind 52..53, humidity 54.
        val expected = hex(
            "C1 00 24 " +
                "08 00 06 00 09 00 0A 01 07 01 0B 01 0C 00 12 01 " +
                "0D 00 0E 00 0F 00 10 00 " +
                "13 00 00 00 00 " +
                "14 14 00 15 14 00 16 14 00 17 14 00 18 00 00 19 00 00 " +
                "1A 00 00 00 00 1B 00 00 00 00 " +
                "1C 00 11 01 " +
                "1D 00 24 00 " +
                "2C 00 00 2D 00 00 2E 00 00 2F 00 00 30 00 00 31 00 00 " +
                "32 00 00 33 00 34 00 00 35 00 36 00 00",
        )
        assertArrayEquals(expected, message)
        assertEquals(36, count(message))
    }

    @Test
    fun encodesTwoHourlyEntries() {
        val message = WeatherMessages.weatherResponse(
            WeatherMessages.Forecast(
                current = WeatherMessages.Current(temperatureC = 20, condition = WeatherMessages.Condition.CLEAR),
                hourly = listOf(
                    WeatherMessages.Hourly(
                        epochSec = 1_700_000_000,
                        temperatureC = 12,
                        condition = WeatherMessages.Condition.RAIN,
                        precipitationPercent = 55,
                        isDay = true,
                    ),
                    WeatherMessages.Hourly(
                        epochSec = 1_700_003_600,
                        temperatureC = -3,
                        condition = WeatherMessages.Condition.CLEAR,
                        isDay = false,
                    ),
                ),
            ),
        )
        // 36 base params plus 6 per hourly entry.
        assertEquals(48, count(message))
        // Param 29 announces two entries; each entry is index, day flag, time
        // (LE32), icon, temperature (LE16), precipitation.
        assertContains(
            message,
            hex(
                "1D 02 " +
                    "1E 00 22 01 1F 00 F1 53 65 20 05 21 0C 00 23 37 " +
                    "1E 01 22 00 1F 10 FF 53 65 20 00 21 FD FF 23 00",
            ),
        )
    }

    @Test
    fun encodesDailyEntriesAndAirQuality() {
        val message = WeatherMessages.weatherResponse(
            WeatherMessages.Forecast(
                current = WeatherMessages.Current(temperatureC = 3, condition = WeatherMessages.Condition.SNOW),
                daily = listOf(
                    WeatherMessages.Daily(
                        epochSec = 0,
                        highC = 10,
                        lowC = -2,
                        condition = WeatherMessages.Condition.SNOW,
                    ),
                ),
                airQuality = WeatherMessages.AirQuality(aqi = 42),
            ),
        )
        // 36 base params plus 7 per daily entry.
        assertEquals(43, count(message))
        assertContains(
            message,
            hex(
                "24 01 " +
                    "25 00 26 00 00 00 00 27 0D 28 0D 29 0D 2A 0A 00 2B FE FF " +
                    "2C 2A 00 2D 00 00",
            ),
        )
    }

    @Test
    fun listsAreCappedToWhatTheBandShows() {
        val hours = (0 until 30).map {
            WeatherMessages.Hourly(epochSec = it.toLong(), temperatureC = it, condition = WeatherMessages.Condition.CLEAR)
        }
        val days = (0 until 10).map {
            WeatherMessages.Daily(epochSec = it.toLong(), highC = it, lowC = 0, condition = WeatherMessages.Condition.CLEAR)
        }
        val message = WeatherMessages.weatherResponse(
            WeatherMessages.Forecast(
                current = WeatherMessages.Current(temperatureC = 0, condition = WeatherMessages.Condition.CLEAR),
                hourly = hours,
                daily = days,
            ),
        )
        assertEquals(
            36 + WeatherMessages.MAX_HOURLY * 6 + WeatherMessages.MAX_DAILY * 7,
            count(message),
        )
        assertContains(message, hex("1D 18"))
        assertContains(message, hex("24 06"))
    }

    // ---- Condition codes ----

    @Test
    fun unknownConditionFallsBackToCloudy() {
        assertEquals(WeatherMessages.Condition.RAIN, WeatherMessages.Condition.from(5))
        assertEquals(WeatherMessages.Condition.CLOUDY, WeatherMessages.Condition.from(99))
        assertEquals(WeatherMessages.Condition.CLOUDY, WeatherMessages.Condition.from(-1))
        // The fallback is what gets encoded for an unknown icon code.
        val message = WeatherMessages.weatherResponse(
            WeatherMessages.Forecast(WeatherMessages.Current(temperatureC = 0, condition = WeatherMessages.Condition.from(99))),
        )
        assertContains(message, hex("10 02"))
    }
}
