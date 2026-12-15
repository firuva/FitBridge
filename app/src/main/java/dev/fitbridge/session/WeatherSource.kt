package dev.fitbridge.session

import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Open-Meteo forecast source for the band's weather screen.
 *
 * [fetch] turns coordinates into a [WeatherMessages.Forecast]. The HTTP request
 * is injected so unit tests never touch the network; the default is a plain
 * HTTPS GET with short timeouts.
 *
 * The response is read by [MiniJson], a tiny defensive extractor: Android ships
 * `org.json` but JVM unit tests do not, and this project adds no dependencies.
 * Nothing here throws - a failed request or unreadable JSON yields null, missing
 * fields yield safe defaults.
 */
class WeatherSource(
    private val fetcher: (url: String) -> String? = ::httpGet,
) {

    /** Forecast for the coordinates, or null when the request or JSON fails. */
    fun fetch(latitude: Double, longitude: Double): WeatherMessages.Forecast? {
        val json = try {
            fetcher(url(latitude, longitude))
        } catch (e: Exception) {
            null
        } ?: return null
        return parse(json)
    }

    private fun parse(json: String): WeatherMessages.Forecast? {
        // Scope to the "current" object first: keys like temperature_2m are
        // repeated in the *_units objects as strings.
        val current = MiniJson.objectBody(json, "current") ?: return null
        val temperature = MiniJson.number(current, "temperature_2m")?.roundToInt() ?: 0
        // -1 is not a WMO code, so a missing code falls back to CLOUDY.
        val condition = condition(MiniJson.number(current, "weather_code")?.roundToInt() ?: -1)
        val humidity = (MiniJson.number(current, "relative_humidity_2m")?.roundToInt() ?: 0)
            .coerceIn(0, 100)
        val wind = MiniJson.number(current, "wind_speed_10m")?.roundToInt()?.coerceAtLeast(0) ?: 0

        val hourly = hourly(MiniJson.objectBody(json, "hourly"))
        val daily = daily(MiniJson.objectBody(json, "daily"))
        val today = daily.firstOrNull()

        return WeatherMessages.Forecast(
            current = WeatherMessages.Current(
                temperatureC = temperature,
                condition = condition,
                highC = today?.highC ?: temperature,
                lowC = today?.lowC ?: temperature,
            ),
            hourly = hourly,
            daily = daily,
            windKmh = wind,
            humidityPercent = humidity,
        )
    }

    private fun hourly(body: String?): List<WeatherMessages.Hourly> {
        if (body == null) return emptyList()
        val times = MiniJson.strings(body, "time")
        val temperatures = MiniJson.numbers(body, "temperature_2m")
        val codes = MiniJson.numbers(body, "weather_code")
        val count = minOf(temperatures.size, codes.size, HOURLY_LIMIT)
        return (0 until count).mapNotNull { i ->
            val temperature = temperatures[i]
            val code = codes[i]
            if (!temperature.isFinite() || !code.isFinite()) return@mapNotNull null
            WeatherMessages.Hourly(
                epochSec = epoch(times.getOrNull(i)),
                temperatureC = temperature.roundToInt(),
                condition = condition(code.roundToInt()),
            )
        }
    }

    private fun daily(body: String?): List<WeatherMessages.Daily> {
        if (body == null) return emptyList()
        val times = MiniJson.strings(body, "time")
        val highs = MiniJson.numbers(body, "temperature_2m_max")
        val lows = MiniJson.numbers(body, "temperature_2m_min")
        val codes = MiniJson.numbers(body, "weather_code")
        val count = minOf(highs.size, lows.size, codes.size, DAILY_LIMIT)
        return (0 until count).mapNotNull { i ->
            val high = highs[i]
            val low = lows[i]
            val code = codes[i]
            if (!high.isFinite() || !low.isFinite() || !code.isFinite()) return@mapNotNull null
            WeatherMessages.Daily(
                epochSec = epoch(times.getOrNull(i)),
                highC = high.roundToInt(),
                lowC = low.roundToInt(),
                condition = condition(code.roundToInt()),
            )
        }
    }

    /** Open-Meteo ISO time ("2026-12-15" or "2026-12-15T10:30") to epoch seconds. */
    private fun epoch(text: String?): Long {
        if (text.isNullOrEmpty()) return 0
        return try {
            if (text.length == DATE_LENGTH) {
                LocalDate.parse(text).atStartOfDay().toEpochSecond(ZoneOffset.UTC)
            } else {
                LocalDateTime.parse(text).toEpochSecond(ZoneOffset.UTC)
            }
        } catch (e: Exception) {
            0
        }
    }

    /** WMO weather code to the closest band condition. */
    private fun condition(wmo: Int): WeatherMessages.Condition = when (wmo) {
        0 -> WeatherMessages.Condition.CLEAR
        1, 2 -> WeatherMessages.Condition.PARTLY_CLOUDY
        3 -> WeatherMessages.Condition.CLOUDY
        45, 48 -> WeatherMessages.Condition.FOG
        in 51..67 -> when (wmo) {
            56, 57, 66, 67 -> WeatherMessages.Condition.SLEET // freezing drizzle/rain
            65 -> WeatherMessages.Condition.HEAVY_RAIN
            else -> WeatherMessages.Condition.RAIN
        }
        in 71..77 -> WeatherMessages.Condition.SNOW
        80, 81 -> WeatherMessages.Condition.RAIN
        82 -> WeatherMessages.Condition.HEAVY_RAIN
        85, 86 -> WeatherMessages.Condition.SNOW
        in 95..99 -> WeatherMessages.Condition.THUNDERSTORM
        else -> WeatherMessages.Condition.CLOUDY
    }

    private fun url(latitude: Double, longitude: Double): String =
        "$BASE_URL?latitude=${coord(latitude)}&longitude=${coord(longitude)}" +
            "&current=temperature_2m,weather_code,relative_humidity_2m,wind_speed_10m" +
            "&hourly=temperature_2m,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min,weather_code" +
            "&timezone=auto&forecast_days=3"

    private companion object {
        const val BASE_URL = "https://api.open-meteo.com/v1/forecast"
        const val TIMEOUT_MS = 5_000
        const val HOURLY_LIMIT = 12
        const val DAILY_LIMIT = 3
        const val DATE_LENGTH = 10
    }
}

/** Coordinates with a '.' decimal separator whatever the device locale. */
private fun coord(value: Double): String = String.format(Locale.US, "%.4f", value)

/** Plain HTTPS GET with short timeouts; null on any failure. */
private fun httpGet(url: String): String? {
    var connection: HttpURLConnection? = null
    try {
        val open = URI(url).toURL().openConnection() as HttpURLConnection
        connection = open
        open.connectTimeout = 5_000
        open.readTimeout = 5_000
        open.requestMethod = "GET"
        open.setRequestProperty("Accept", "application/json")
        if (open.responseCode !in 200..299) return null
        return open.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (e: Exception) {
        return null
    } finally {
        connection?.disconnect()
    }
}

/**
 * Minimal JSON reader for the shapes Open-Meteo returns: the raw value of a
 * key, the body of an object/array, numbers, number arrays and string arrays.
 * It is a scanner, not a parser: it never throws and returns null/empty for
 * anything unexpected.
 */
private object MiniJson {

    /** Raw value text after `"key":` (first match outside strings), or null. */
    fun raw(text: String, key: String): String? {
        val token = "\"$key\""
        var from = 0
        while (true) {
            val at = text.indexOf(token, from)
            if (at < 0) return null
            from = at + token.length
            if (insideString(text, at)) continue
            var i = skipSpace(text, from)
            if (i >= text.length || text[i] != ':') continue
            i = skipSpace(text, i + 1)
            return text.substring(i, valueEnd(text, i))
        }
    }

    /** Inner text of an object value, without the outer braces. */
    fun objectBody(text: String, key: String): String? = body(text, key, '{', '}')

    /** Inner text of an array value, without the outer brackets. */
    fun arrayBody(text: String, key: String): String? = body(text, key, '[', ']')

    private fun body(text: String, key: String, open: Char, close: Char): String? {
        val value = raw(text, key)?.trim() ?: return null
        if (value.length < 2 || value.first() != open || value.last() != close) return null
        return value.substring(1, value.length - 1)
    }

    fun number(text: String, key: String): Double? = raw(text, key)?.trim()?.toDoubleOrNull()

    /** Flat number array; entries that are not numbers come back as NaN. */
    fun numbers(text: String, key: String): List<Double> =
        arrayBody(text, key)?.split(',')?.map { it.trim().toDoubleOrNull() ?: Double.NaN } ?: emptyList()

    /** Flat string array; non-string entries are dropped. */
    fun strings(text: String, key: String): List<String> =
        arrayBody(text, key)?.split(',')?.mapNotNull { part ->
            val value = part.trim()
            if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
                value.substring(1, value.length - 1)
            } else {
                null
            }
        } ?: emptyList()

    private fun skipSpace(text: String, start: Int): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    /** Index just past the value that starts at [start]. */
    private fun valueEnd(text: String, start: Int): Int = when {
        start >= text.length -> start
        text[start] == '{' -> matching(text, start, '{', '}')
        text[start] == '[' -> matching(text, start, '[', ']')
        text[start] == '"' -> stringEnd(text, start)
        else -> {
            var i = start
            while (i < text.length && text[i] != ',' && text[i] != '}' && text[i] != ']') i++
            i
        }
    }

    /** Index just past the bracket that closes the one at [start]. */
    private fun matching(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var i = start
        while (i < text.length) {
            when {
                text[i] == '"' -> i = stringEnd(text, i)
                text[i] == open -> {
                    depth++
                    i++
                }
                text[i] == close -> {
                    depth--
                    if (depth == 0) return i + 1
                    i++
                }
                else -> i++
            }
        }
        return text.length
    }

    /** Index just past the closing quote of the string starting at [start]. */
    private fun stringEnd(text: String, start: Int): Int {
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
        return text.length
    }

    /** Whether [index] sits inside a JSON string literal. */
    private fun insideString(text: String, index: Int): Boolean {
        var inString = false
        var i = 0
        while (i < index) {
            when {
                inString && text[i] == '\\' -> i++
                text[i] == '"' -> inString = !inString
            }
            i++
        }
        return inString
    }
}
