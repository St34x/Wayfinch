// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalTime
import java.util.Locale

/** T1.74: the pure part of [UiLocale]; the platform adapter (LocaleManager, DateFormat) has no JVM test. */
class UiLocaleTest {
    private fun tag(vararg tags: String) = UiLocale.tag(tags.map { Locale.forLanguageTag(it) })

    @Test
    fun `no app locale resolves to en`() {
        assertEquals("en", UiLocale.tag(emptyList()))
    }

    @Test
    fun `the first app locale wins as a BCP 47 tag`() {
        assertEquals("de-DE", tag("de-DE"))
        assertEquals("fr", tag("fr"))
        assertEquals("pt-BR", tag("pt-BR", "en"))
    }

    @Test
    fun `an undefined locale falls back to en`() {
        assertEquals("en", tag("und"))
        assertEquals("en", UiLocale.tag(listOf(Locale.ROOT)))
    }

    @Test
    fun `times follow the 24-hour setting and the app locale`() {
        val t = LocalTime.of(14, 5)
        assertEquals("14:05", UiLocale.timeFormatter(Locale.forLanguageTag("de-DE"), "HH:mm").format(t))
        assertEquals("2:05 PM", UiLocale.timeFormatter(Locale.forLanguageTag("en"), "h:mm a").format(t))
    }
}
