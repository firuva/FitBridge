package dev.fitbridge.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherSourceTest {

    /** Open-Meteo shaped response: units objects repeat the data keys as strings. */
    private val openMeteoJson = """
        {
          "latitude": 55.7558,
          "longitude": 37.6173,
          "generationtime_ms": 0.123,
          "utc_offset_seconds": 10800,
          "timezone": "Europe/Moscow",
          "elevation": 150.0,
          "current_units": {
            "time": "iso8601",
            "interval": "seconds",
            "temperature_2m": "°C",
            "relative_humidity_2m": "%",
            "weather_code": "wmo code",
            "wind_speed_10m": "km/h"
          },
          "current": {
            "time": "2026-12-15T10:30",
            "interval": 900,
            "temperature_2m": 2.4,
            "relative_humidity_2m": 87,
            "weather_code": 61,
            "wind_speed_10m": 14.8
          },
          "hourly_units": {
            "time": "iso8601",
            "temperature_2m": "°C",
            "weather_code": "wmo code"
          },
          "hourly": {
            "time": [
              "2026-12-15T00:00", "2026-12-15T01:00", "2026-12-15T02:00", "2026-12-15T03:00",
              "2026-12-15T04:00", "2026-12-15T05:00", "2026-12-15T06:00", "2026-12-15T07:00",
              "2026-12-15T08:00", "2026-12-15T09:00", "2026-12-15T10:00", "2026-12-15T11:00",
              "2026-12-15T12:00", "2026-12-15T13:00"
            ],
            "temperature_2m": [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13],
            "weather_code": [0, 3, 0, 3, 0, 3, 0, 3, 0, 3, 0, 3, 0, 3]
          },
          "daily_units": {
            "time": "iso8601",
            "weather_code": "wmo code",
            "temperature_2m_max": "°C",
            "temperature_2m_min": "°C"
          },
          "daily": {
            "time": ["2026-12-15", "2026-12-16", "2026-12-17"],
            "weather_code": [61, 3, 0],
            "temperature_2m_max": [5.2, 6.0, -1.4],
            "temperature_2m_min": [-2.6, -0.2, -8.0]
          }
        }
    """.trimIndent()

    private fun source(json: String): WeatherSource = WeatherSource { json }

    private fun conditionFor(code: Int): WeatherMessages.Condition? =
        source("""{"current": {"temperature_2m": 10, "weather_code": $code}}""")
            .fetch(0.0, 0.0)?.current?.condition

    // ---- Parsing ----

    @Test
    fun parsesFullOpenMeteoResponse() {
        val forecast = source(openMeteoJson).fetch(55.7558, 37.6173)

        assertNotNull(forecast)
        forecast!!
        // Values come from "current", not the "current_units" strings.
        assertEquals(2, forecast.current.temperatureC)
        assertEquals(WeatherMessages.Condition.RAIN, forecast.current.condition)
        // High/low come from daily[0].
        assertEquals(5, forecast.current.highC)
        assertEquals(-3, forecast.current.lowC)
        assertEquals(87, forecast.humidityPercent)
        assertEquals(15, forecast.windKmh)

        // Hourly is capped to 12 of the 14 entries, with real timestamps.
        assertEquals(12, forecast.hourly.size)
        assertEquals(1_797_292_800L, forecast.hourly.first().epochSec) // 2026-12-15T00:00Z
        assertEquals(0, forecast.hourly.first().temperatureC)
        assertEquals(WeatherMessages.Condition.CLEAR, forecast.hourly.first().condition)

        // Three daily entries from three forecast days.
        assertEquals(3, forecast.daily.size)
        assertEquals(6, forecast.daily[1].highC)
        assertEquals(-8, forecast.daily[2].lowC)
    }

    @Test
    fun buildsOpenMeteoUrl() {
        var requested = ""
        WeatherSource { url ->
            requested = url
            null
        }.fetch(55.7558, 37.6173)

        assertTrue(requested, requested.startsWith("https://api.open-meteo.com/v1/forecast?"))
        assertTrue(requested, requested.contains("latitude=55.7558&longitude=37.6173"))
        assertTrue(requested, requested.contains("current=temperature_2m,weather_code,relative_humidity_2m,wind_speed_10m"))
        assertTrue(requested, requested.contains("hourly=temperature_2m,weather_code"))
        assertTrue(requested, requested.contains("daily=temperature_2m_max,temperature_2m_min,weather_code"))
        assertTrue(requested, requested.contains("timezone=auto"))
        assertTrue(requested, requested.contains("forecast_days=3"))
    }

    // ---- WMO condition mapping ----

    @Test
    fun mapsWmoCodesToConditions() {
        assertEquals(WeatherMessages.Condition.CLEAR, conditionFor(0))
        assertEquals(WeatherMessages.Condition.CLOUDY, conditionFor(3))
        assertEquals(WeatherMessages.Condition.FOG, conditionFor(45))
        assertEquals(WeatherMessages.Condition.RAIN, conditionFor(61))
        assertEquals(WeatherMessages.Condition.SNOW, conditionFor(71))
        assertEquals(WeatherMessages.Condition.THUNDERSTORM, conditionFor(95))
        // Unknown code falls back to CLOUDY.
        assertEquals(WeatherMessages.Condition.CLOUDY, conditionFor(1234))
    }

    // ---- Failures and defaults ----

    @Test
    fun nullFetcherResultReturnsNull() {
        assertNull(WeatherSource { null }.fetch(0.0, 0.0))
        assertNull(WeatherSource { throw java.io.IOException("offline") }.fetch(0.0, 0.0))
    }

    @Test
    fun malformedJsonReturnsNull() {
        assertNull(source("{not json").fetch(0.0, 0.0))
        assertNull(source("""{"current": [1, 2]}""").fetch(0.0, 0.0))
        assertNull(source("").fetch(0.0, 0.0))
    }

    @Test
    fun missingCurrentFieldsUseSafeDefaults() {
        val forecast = source("""{"current": {"weather_code": 0}}""").fetch(0.0, 0.0)

        assertNotNull(forecast)
        forecast!!
        assertEquals(0, forecast.current.temperatureC)
        assertEquals(0, forecast.current.highC)
        assertEquals(0, forecast.current.lowC)
        assertEquals(WeatherMessages.Condition.CLEAR, forecast.current.condition)
        assertEquals(0, forecast.humidityPercent)
        assertEquals(0, forecast.windKmh)
        assertEquals(0, forecast.hourly.size)
        assertEquals(0, forecast.daily.size)
    }
}
