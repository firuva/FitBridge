package dev.fitbridge.session

import java.util.Locale

/**
 * The band's language table and the two parameters that tell it which locale
 * and clock style the phone uses.
 *
 * Every supported language has a numeric id from the firmware's resource
 * list. Some languages ship separate resources per region, so a
 * language+region pair can have its own id (Brazilian vs European Portuguese,
 * Simplified vs Traditional Chinese, ...). Unknown locales fall back to
 * English so the band never ends up with an invalid id.
 *
 * The object is pure Kotlin apart from [java.util.Locale] so it is fully unit
 * testable on the JVM. The only phone setting involved is the 12/24-hour
 * choice: Android callers pass
 * `Settings.System.getString(resolver, Settings.System.TIME_12_24)` to
 * [is24Hour] and send [timeFormatParam] as OOBE InitSettings param 5.
 */
object BandLanguage {

    /** English id: used for English and for every locale the band does not know. */
    const val FALLBACK_ID = 13

    /** Settings-service message id for the language message. */
    private const val MSG_LANGUAGE = 1

    /** Language message param carrying the locale id as a little-endian short. */
    private const val PARAM_LOCALE = 4

    /** OOBE InitSettings param carrying the 24-hour flag. */
    private const val PARAM_TIME_FORMAT = 5

    /** Base id per language, used when the region has no dedicated resources. */
    private val languageIds: Map<String, Int> = mapOf(
        "ar" to 0,
        "az" to 2,
        "be" to 92,
        "bg" to 4,
        "bn" to 79,
        "bs" to 7,
        "ca" to 8,
        "cs" to 9,
        "da" to 10,
        "de" to 11,
        "el" to 12,
        "en" to 13,
        "es" to 14,
        "et" to 101,
        "eu" to 91,
        "fa" to 17,
        "fi" to 18,
        "fil" to 19,
        "fr" to 20,
        "ga" to 21,
        "gl" to 104,
        "he" to 31,
        "hi" to 24,
        "hr" to 25,
        "hu" to 26,
        "hy" to 90,
        "id" to 28,
        "is" to 29,
        "it" to 30,
        "ja" to 32,
        "ka" to 105,
        "kk" to 34,
        "ko" to 37,
        "ky" to 38,
        "lt" to 40,
        "lv" to 41,
        "mk" to 43,
        "mn" to 45,
        "mr" to 46,
        "ms" to 47,
        "nb" to 49,
        "nl" to 51,
        "pl" to 54,
        "pt" to 82,
        "ro" to 56,
        "ru" to 57,
        "sk" to 59,
        "sl" to 60,
        "sq" to 61,
        "sr" to 62,
        "sv" to 63,
        "tg" to 87,
        "th" to 68,
        "tk" to 88,
        "tr" to 69,
        "uk" to 71,
        "ur" to 72,
        "uz" to 89,
        "vi" to 73,
        "zh" to 96,
    )

    /** Region variants the band ships as separate resources, keyed "language-country". */
    private val regionIds: Map<String, Int> = mapOf(
        "bn-in" to 93,
        "en-ca" to 77,
        "en-ph" to 78,
        "en-us" to 100,
        "es-us" to 83,
        "fr-ca" to 84,
        "pt-pt" to 55,
        "zh-hk" to 80,
        "zh-tw" to 81,
    )

    /**
     * Band locale id for an Android locale: exact language+region first, then
     * the bare language, then English.
     */
    fun localeId(locale: Locale): Int {
        val language = normalize(locale.language)
        if (locale.country.isNotEmpty()) {
            regionIds["$language-${locale.country.lowercase()}"]?.let { return it }
        }
        // Traditional Chinese without a region still means the Taiwan resources.
        if (language == "zh" && locale.script == "Hant") return regionIds.getValue("zh-tw")
        return languageIds[language] ?: FALLBACK_ID
    }

    /** Band locale id for a language tag such as "ru", "en-US" or "zh_Hant_TW". */
    fun localeId(tag: String): Int =
        localeId(Locale.forLanguageTag(tag.trim().replace('_', '-')))

    /**
     * Language message for the Settings service: fixed request id 1 with
     * param 4 = locale id, e.g. locale 57 -> `01 04 39 00`.
     */
    fun languageMessage(localeId: Int): ByteArray {
        require(localeId in 0..0xFFFF) { "locale id out of range: $localeId" }
        return byteArrayOf(
            MSG_LANGUAGE.toByte(),
            PARAM_LOCALE.toByte(),
            (localeId and 0xFF).toByte(),
            ((localeId shr 8) and 0xFF).toByte(),
        )
    }

    /**
     * True when the phone shows a 24-hour clock. [hourFormat] is Android's
     * `Settings.System.TIME_12_24` value: "12", "24" or null when unset. The
     * band defaults to 24-hour, so anything but an explicit "12" means 24h.
     */
    fun is24Hour(hourFormat: String?): Boolean = hourFormat?.trim() != "12"

    /** OOBE InitSettings param 5: 1 for a 24-hour clock, 0 for 12-hour. */
    fun timeFormatParam(is24Hour: Boolean): ByteArray =
        byteArrayOf(PARAM_TIME_FORMAT.toByte(), if (is24Hour) 1 else 0)

    /** [timeFormatParam] straight from the `TIME_12_24` setting value. */
    fun timeFormatParam(hourFormat: String?): ByteArray = timeFormatParam(is24Hour(hourFormat))

    /** Android and Java disagree on old ISO codes; the band table uses the new ones. */
    private fun normalize(language: String): String = when (val code = language.lowercase()) {
        "iw" -> "he"
        "in" -> "id"
        "tl" -> "fil"
        else -> code
    }
}
