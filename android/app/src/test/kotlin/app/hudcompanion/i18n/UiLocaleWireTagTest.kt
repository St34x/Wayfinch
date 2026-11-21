// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalTime
import java.util.Locale

/**
 * T1.74: the tag [UiLocale] reports is what `hello.uiLocale` carries (T1.78), so it must pass the wire definition in
 * `protocol/envelope.schema.json` (`$defs/langTag`, read from the file here), and when no app language is picked it is
 * the language the phone resolved its resources to (the app language defaults to the phone's language).
 */
class UiLocaleWireTagTest {
    private val langTag = schemaLangTag()

    private class WireTag(
        val pattern: Regex,
        val maxLength: Int,
    )

    private fun schemaLangTag(): WireTag {
        val schema = File(androidRoot.parentFile, "protocol/envelope.schema.json").readText()
        val block = Regex(""""langTag"\s*:\s*\{(.*?)\n    \}""", RegexOption.DOT_MATCHES_ALL)
        val definition = checkNotNull(block.find(schema))
        val body = definition.groupValues[1]
        val pattern = checkNotNull(Regex(""""pattern"\s*:\s*"((?:\\.|[^"\\])*)"""").find(body)).groupValues[1]
        val maxLength = checkNotNull(Regex(""""maxLength"\s*:\s*(\d+)""").find(body)).groupValues[1].toInt()
        return WireTag(Regex(pattern.replace("\\\\", "\\")), maxLength)
    }

    private fun lang(tag: String) = Locale.forLanguageTag(tag)

    private fun assertWireValid(tag: String) {
        assertTrue(langTag.pattern.matches(tag), "not a wire tag: $tag")
        assertTrue(tag.toByteArray().size <= langTag.maxLength, "over ${langTag.maxLength} bytes: $tag")
        assertEquals(tag.substringBefore('-').lowercase(), tag.substringBefore('-'), "language not lower case: $tag")
    }

    @Test
    fun `the wire definition was read from the schema`() {
        assertEquals(35, langTag.maxLength)
        assertTrue(langTag.pattern.matches("pt-BR") && langTag.pattern.matches("en"))
        assertTrue(!langTag.pattern.matches("english") && !langTag.pattern.matches("en-US-u-ca-gregory"))
    }

    @Test
    fun `the tags of locales that break the wire pattern as they are come out valid`() {
        val problems =
            listOf(
                "en-US-u-fw-mon-mu-celsius",
                "ja-JP-u-ca-japanese",
                "en-US-u-ca-gregory-fw-mon-mu-fahrenhe-nu-latn",
                "und",
                "und-US",
                "und-Latn",
                "und-POSIX",
                "en-XA",
                "ar-XB",
                "en-x-private",
                "zh-Hant-TW",
                "es-419",
                "sr-Latn-RS",
                "ca-ES-valencia",
                "de-DE-1996",
                "sl-rozaj-biske-1994-1901-nedis-solba-osojs",
            )
        problems.forEach { assertWireValid(UiLocale.tag(listOf(lang(it)))) }
    }

    @Test
    fun `every locale the JDK knows, with and without a Unicode extension, comes out valid`() {
        val all = Locale.getAvailableLocales().toList()
        assertTrue(all.size > 500, "too few locales: ${all.size}")
        for (locale in all) {
            assertWireValid(UiLocale.tag(listOf(locale)))
            val withKeyword = Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("nu", "latn")
            assertWireValid(UiLocale.tag(listOf(withKeyword.build())))
        }
    }

    @Test
    fun `without an app language the language of the resolved resources is reported`() {
        assertEquals("de", UiLocale.tag(emptyList(), "de"))
        assertEquals("pt-BR", UiLocale.tag(emptyList(), "pt-BR"))
        assertEquals("de-AT", UiLocale.tag(listOf(Locale.ROOT), "de-AT"))
        assertEquals("en", UiLocale.tag(emptyList()))
    }

    @Test
    fun `an app language the user picked wins over the resolved resources`() {
        assertEquals("fr-CA", UiLocale.tag(listOf(lang("fr-CA")), "de"))
        assertEquals("en", UiLocale.tag(listOf(lang("en")), "de"))
    }

    @Test
    fun `a resource tag that is no use on the wire is cleaned or replaced by en`() {
        assertEquals("en-US", UiLocale.tag(emptyList(), "en-US-u-fw-mon"))
        assertEquals("en", UiLocale.tag(emptyList(), "und-US"))
        assertEquals("en", UiLocale.tag(emptyList(), "not a tag"))
        assertEquals("en", UiLocale.tag(emptyList(), ""))
        assertEquals("ar", UiLocale.tag(emptyList(), "ar-XB"))
    }

    @Test
    fun `the 12-hour marker goes where the locale puts it`() {
        val afternoon = LocalTime.of(14, 5)
        assertEquals("오후 2:05", UiLocale.timeFormatter(lang("ko"), "a h:mm").format(afternoon))
        assertEquals("2:05 PM", UiLocale.timeFormatter(lang("en"), "h:mm a").format(afternoon))
    }

    @Test
    fun `a no-break space from the platform pattern becomes a plain space`() {
        val afternoon = LocalTime.of(14, 5)
        assertEquals("2:05 PM", UiLocale.timeFormatter(lang("en"), "h:mm\u202fa").format(afternoon))
        assertEquals("2:05 PM", UiLocale.timeFormatter(lang("en"), "h:mm\u00a0a").format(afternoon))
    }
}
