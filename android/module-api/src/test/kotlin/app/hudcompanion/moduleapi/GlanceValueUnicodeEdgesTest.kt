// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GLANCE_TEXT_FALLBACK
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.moduleapi.glance.declaresGlance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Texts at the edge of the glance charset, and the declared-kind check with kinds that only look alike. */
class GlanceValueUnicodeEdgesTest {
    private fun shown(text: String?): String? = GlanceValue(GlyphId.SUN, text).shownText()

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["12345", ":::::", "+-%cF", "-", "F"])
    fun `five characters of the charset are shown as they are`(text: String) {
        assertEquals(text, shown(text))
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["\uFF11\uFF12", "\uD83D\uDE00", "12\u00A0", "5c\n", "c\u200B", "f", "N/A"])
    fun `a text next to the charset is shown as two dashes`(text: String) {
        assertEquals(GLANCE_TEXT_FALLBACK, shown(text))
    }

    @Test
    fun `six characters of the charset are one too many and a missing text is never allowed`() {
        assertEquals(GLANCE_TEXT_FALLBACK, shown("123456"))
        assertEquals(GLANCE_TEXT_FALLBACK, shown("::::::"))
        assertFalse(GlanceValue(GlyphId.SUN).textAllowed())
        assertEquals(null, GlanceValue(GlyphId.SUN).shownText())
    }

    @Test
    fun `only the exact declared kind is declared`() {
        val manifest = withGlances(glance("weather.temperature"))
        assertTrue(declaresGlance(manifest, "weather.temperature"))
        val kinds = listOf("Weather.temperature", "weather.temperature ", "weather.temperature\n", "weather.temp", "")
        for (kind in kinds) {
            assertFalse(declaresGlance(manifest, kind), kind)
        }
    }
}
