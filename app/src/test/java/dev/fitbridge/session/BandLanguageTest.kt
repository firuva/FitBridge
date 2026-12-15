package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class BandLanguageTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun commonLocalesMapToBandIds() {
        val expected = mapOf(
            "ru" to 57,
            "en" to 13,
            "de" to 11,
            "fr" to 20,
            "es" to 14,
            "it" to 30,
            "pt" to 82,
            "pl" to 54,
            "uk" to 71,
            "tr" to 69,
            "ar" to 0,
            "zh" to 96,
            "ja" to 32,
            "ko" to 37,
            "hi" to 24,
        )
        expected.forEach { (tag, id) ->
            assertEquals("tag $tag", id, BandLanguage.localeId(tag))
        }
    }

    @Test
    fun localeObjectAndTagAgree() {
        assertEquals(57, BandLanguage.localeId(Locale("ru", "RU")))
        assertEquals(20, BandLanguage.localeId(Locale.FRENCH))
        assertEquals(BandLanguage.localeId(Locale.US), BandLanguage.localeId("en-US"))
    }

    @Test
    fun regionVariantsUseTheirOwnResources() {
        assertEquals(100, BandLanguage.localeId("en-US"))
        assertEquals(77, BandLanguage.localeId("en-CA"))
        assertEquals(78, BandLanguage.localeId("en-PH"))
        assertEquals(55, BandLanguage.localeId("pt-PT"))
        assertEquals(84, BandLanguage.localeId("fr-CA"))
        assertEquals(83, BandLanguage.localeId("es-US"))
        assertEquals(81, BandLanguage.localeId("zh-TW"))
        assertEquals(80, BandLanguage.localeId("zh-HK"))
        assertEquals(96, BandLanguage.localeId("zh-CN"))
        assertEquals(93, BandLanguage.localeId("bn-IN"))
        // Eurasian Portuguese falls back to the Brazil resources.
        assertEquals(82, BandLanguage.localeId("pt-BR"))
        // Regions without dedicated resources use the language id.
        assertEquals(11, BandLanguage.localeId("de-AT"))
        assertEquals(57, BandLanguage.localeId("ru-RU"))
    }

    @Test
    fun traditionalChineseScriptSelectsTaiwan() {
        assertEquals(81, BandLanguage.localeId("zh-Hant"))
        assertEquals(96, BandLanguage.localeId("zh-Hans"))
    }

    @Test
    fun underscoreTagsAndCaseAreAccepted() {
        assertEquals(57, BandLanguage.localeId("ru_RU"))
        assertEquals(100, BandLanguage.localeId("EN-us"))
        assertEquals(57, BandLanguage.localeId(" RU "))
    }

    @Test
    fun legacyAndroidCodesMapToModernLanguages() {
        assertEquals(31, BandLanguage.localeId("iw"))
        assertEquals(28, BandLanguage.localeId("in"))
        assertEquals(19, BandLanguage.localeId("tl"))
    }

    @Test
    fun unknownLocaleFallsBackToEnglish() {
        assertEquals(BandLanguage.FALLBACK_ID, BandLanguage.localeId("xx"))
        assertEquals(13, BandLanguage.localeId(""))
        assertEquals(13, BandLanguage.localeId(Locale.forLanguageTag("qaa")))
        assertEquals(13, BandLanguage.localeId("zz-ZZ"))
    }

    @Test
    fun languageMessageBytes() {
        assertArrayEquals(hex("01043900"), BandLanguage.languageMessage(57))
        assertArrayEquals(hex("01040d00"), BandLanguage.languageMessage(13))
        assertArrayEquals(hex("01040000"), BandLanguage.languageMessage(0))
        // Little-endian short for ids above 255.
        assertArrayEquals(hex("01040101"), BandLanguage.languageMessage(257))
    }

    @Test
    fun languageMessageRejectsOutOfRangeIds() {
        val error = runCatching { BandLanguage.languageMessage(-1) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(runCatching { BandLanguage.languageMessage(0x10000) }.isFailure)
    }

    @Test
    fun hourFormatDetection() {
        assertFalse(BandLanguage.is24Hour("12"))
        assertTrue(BandLanguage.is24Hour("24"))
        // Unset means the system default, which the band treats as 24-hour.
        assertTrue(BandLanguage.is24Hour(null))
        assertTrue(BandLanguage.is24Hour(""))
        // Surrounding whitespace is ignored.
        assertFalse(BandLanguage.is24Hour(" 12 "))
        assertTrue(BandLanguage.is24Hour(" 24 "))
    }

    @Test
    fun timeFormatParamBytes() {
        assertArrayEquals(hex("0501"), BandLanguage.timeFormatParam(true))
        assertArrayEquals(hex("0500"), BandLanguage.timeFormatParam(false))
        assertArrayEquals(hex("0500"), BandLanguage.timeFormatParam("12"))
        assertArrayEquals(hex("0501"), BandLanguage.timeFormatParam("24"))
        assertArrayEquals(hex("0501"), BandLanguage.timeFormatParam(null))
    }
}
