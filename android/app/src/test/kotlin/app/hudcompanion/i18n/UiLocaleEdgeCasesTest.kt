// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.UnsupportedTemporalTypeException
import java.util.Locale

/**
 * QA of T1.74: edge cases of the pure part of [UiLocale]. The tag goes to the HUD and to `hello.uiLocale`, so what
 * matters is what string comes out for the locales Android really hands over (script, region, pseudo-locales,
 * extensions) and for the ones it should not.
 */
class UiLocaleEdgeCasesTest {
    private fun tag(vararg locales: Locale) = UiLocale.tag(locales.toList())

    private fun lang(tag: String) = Locale.forLanguageTag(tag)

    @Test
    fun `script and region subtags survive`() {
        assertEquals("zh-Hant-TW", tag(lang("zh-Hant-TW")))
        assertEquals("zh-Hans-CN", tag(lang("zh-Hans-CN")))
        assertEquals("sr-Latn", tag(lang("sr-Latn")))
        assertEquals("sr-Latn-RS", tag(lang("sr-Latn-RS")))
        val builder = Locale.Builder().setLanguage("sr")
        assertEquals("sr-Latn", tag(builder.setScript("Latn").build()))
        assertEquals("zh-TW", tag(Locale.of("zh", "TW")))
        assertEquals("es-419", tag(lang("es-419")))
    }

    @Test
    fun `a platform pseudo-locale is reported as its base language`() {
        assertEquals("en", tag(lang("en-XA")))
        assertEquals("ar", tag(lang("ar-XB")))
        assertEquals("en", tag(Locale.of("en", "XA")))
        assertEquals("ar", tag(Locale.of("ar", "XB")))
        assertEquals("ar-EG", tag(lang("ar-EG")))
    }

    @Test
    fun `case is normalised to the BCP 47 form`() {
        assertEquals("en-US", tag(lang("EN-us")))
        assertEquals("zh-Hant-TW", tag(lang("ZH-hant-tw")))
    }

    @Test
    fun `legacy language codes are reported by their current code`() {
        assertEquals("he", tag(Locale.of("iw")))
        assertEquals("id-ID", tag(Locale.of("in", "ID")))
        assertEquals("yi", tag(Locale.of("ji")))
    }

    @Test
    fun `only the first locale decides, even when it is undefined`() {
        assertEquals("pt-BR", tag(lang("pt-BR"), lang("en"), lang("de")))
        assertEquals("en", tag(Locale.ROOT, lang("de-DE")))
    }

    @Test
    fun `a language that is not well-formed falls back to en`() {
        assertEquals("en", tag(Locale.of("not a language")))
        assertEquals("en", tag(Locale.of("")))
    }

    @Test
    fun `Unicode and private-use extensions are dropped from the tag`() {
        assertEquals("ar-EG", tag(lang("ar-EG-u-nu-latn")))
        assertEquals("fr-FR", tag(lang("fr-FR-u-fw-mon")))
        assertEquals("en-US", tag(lang("en-US-u-fw-mon-mu-celsius")))
        assertEquals("ja-JP", tag(lang("ja-JP-u-ca-japanese")))
        assertEquals("en-US", tag(lang("en-US-x-private")))
        assertEquals("en", tag(lang("en-x-private")))
        assertEquals("en-US", tag(lang("en-US-u-ca-gregory-fw-mon-mu-fahrenhe-nu-latn")))
    }

    @Test
    fun `a locale without a language is reported as en whatever else it carries`() {
        assertEquals("en", tag(Locale.of("", "US")))
        assertEquals("en", tag(Locale.Builder().setVariant("POSIX").build()))
        assertEquals("en", tag(lang("und-US")))
        assertEquals("en", tag(lang("und-Latn")))
        assertEquals("en", tag(lang("und-POSIX")))
        assertEquals("en", tag(lang("und-u-nu-latn")))
    }

    @Test
    fun `a tag over 35 bytes falls back to its language`() {
        val long = lang("sl-rozaj-biske-1994-1901-nedis-solba-osojs")
        assertTrue(long.toLanguageTag().length > 35, long.toLanguageTag())
        assertEquals("sl", tag(long))
    }

    @Test
    fun `every result parses back to itself as a BCP 47 tag`() {
        val tags = listOf("en", "de-DE", "zh-Hant-TW", "sr-Latn", "en-XA", "ar-XB", "es-419", "ar-EG-u-nu-latn")
        for (t in tags) {
            val out = tag(lang(t))
            assertEquals(out, Locale.forLanguageTag(out).toLanguageTag(), t)
            assertFalse(out.contains("_"), out)
        }
    }

    @Test
    fun `an empty list and a list of undefined locales give en`() {
        assertEquals("en", UiLocale.tag(emptyList()))
        assertEquals("en", UiLocale.tag(listOf(lang("und"))))
        assertEquals("en", UiLocale.tag(listOf(Locale.ROOT, Locale.ROOT)))
    }

    private val afternoon = LocalTime.of(14, 5)

    private fun format(
        tag: String,
        is24Hour: Boolean,
        time: LocalTime,
    ) = UiLocale.timeFormatter(lang(tag), if (is24Hour) "HH:mm" else "h:mm a").format(time)

    @Test
    fun `the 24-hour form pads the hour and drops the day period`() {
        assertEquals("00:05", format("en", true, LocalTime.of(0, 5)))
        assertEquals("09:07", format("en-US", true, LocalTime.of(9, 7)))
        assertEquals("12:00", format("de-DE", true, LocalTime.NOON))
        assertEquals("23:59", format("ja-JP", true, LocalTime.of(23, 59, 59)))
    }

    @Test
    fun `the 12-hour form has no padded hour, 12 at midnight and noon, and a plain space before the marker`() {
        assertEquals("12:05 AM", format("en", false, LocalTime.of(0, 5)))
        assertEquals("12:00 PM", format("en", false, LocalTime.NOON))
        assertEquals("1:00 PM", format("en", false, LocalTime.of(13, 0)))
        assertEquals("11:59 PM", format("en-US", false, LocalTime.of(23, 59)))
        assertEquals("9:07 AM", format("en", false, LocalTime.of(9, 7)))
        assertFalse(format("en", false, afternoon).contains('\u202f'))
        assertFalse(format("en", false, afternoon).contains('\u00a0'))
    }

    @Test
    fun `the marker follows the app locale and the digits stay ASCII`() {
        assertTrue(format("ja-JP", false, afternoon).contains("午後"), format("ja-JP", false, afternoon))
        assertEquals("14:05", format("ar-EG", true, afternoon))
        assertEquals("14:05", format("hi-IN-u-nu-deva", true, afternoon))
        assertEquals("2:05 pm", format("en-GB", false, afternoon))
    }

    @Test
    fun `a formatter ignores seconds and needs a zone for an Instant`() {
        assertEquals("14:05", format("en", true, LocalTime.of(14, 5, 59)))
        val formatter = UiLocale.timeFormatter(Locale.ENGLISH, "HH:mm")
        assertThrows(UnsupportedTemporalTypeException::class.java) { formatter.format(Instant.EPOCH) }
    }

    @Test
    fun `an undefined locale still formats`() {
        assertEquals("2:05 PM", UiLocale.timeFormatter(Locale.ROOT, "h:mm a").format(afternoon))
        assertEquals("14:05", UiLocale.timeFormatter(Locale.ROOT, "HH:mm").format(afternoon))
    }
}
