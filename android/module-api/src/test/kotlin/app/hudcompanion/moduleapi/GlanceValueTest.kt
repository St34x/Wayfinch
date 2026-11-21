// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GLANCE_CHARSET
import app.hudcompanion.moduleapi.glance.GLANCE_TEXT_FALLBACK
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** A glance value is an icon and at most five characters of the glance charset; anything else is shown as `--`. */
class GlanceValueTest {
    private fun shown(text: String?): String? = GlanceValue(GlyphId.CLOUD, text).shownText()

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["27c", "87%", "07:00", "99+", "-3c", "72F", "3", "--", "0123%"])
    fun `a text of the charset up to five characters is shown as it is`(text: String) {
        assertTrue(GlanceValue(GlyphId.CLOUD, text).textAllowed())
        assertEquals(text, shown(text))
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = ["012345", "27C", "a", "27 c", "1.5", "é3", "27°", "99,9", "\u0661", "ｆ", "1\n2", "c\u0000"],
    )
    fun `a text outside the charset or over five characters is shown as two dashes`(text: String) {
        assertFalse(GlanceValue(GlyphId.CLOUD, text).textAllowed())
        assertEquals(GLANCE_TEXT_FALLBACK, shown(text))
    }

    @Test
    fun `an empty text and a very long text are shown as two dashes, a missing text as none`() {
        assertEquals("--", shown(""))
        assertEquals("--", shown("1".repeat(1_000_000)))
        assertEquals(null, shown(null))
        assertFalse(GlanceValue(GlyphId.CLOUD).textAllowed())
    }

    @Test
    fun `the fallback and the charset are the ones the design names`() {
        assertEquals("--", GLANCE_TEXT_FALLBACK)
        assertEquals(setOf('%', ':', '-', '+', 'c', 'F') + ('0'..'9'), GLANCE_CHARSET.toSet())
        assertEquals(GLANCE_CHARSET.length, GLANCE_CHARSET.toSet().size)
    }

    @Test
    fun `the icon list is closed and has the names of the design`() {
        val expected =
            "cloud sun rain snow fog storm moon bell battery-0 battery-1 battery-2 battery-3 battery-4 " +
                "charging alarm list link-on link-wait link-off phone"
        assertEquals(expected.split(' '), GlyphId.entries.map { it.wire })
    }

    @Test
    fun `a value has the icon and the text and equals another with the same two`() {
        val value = GlanceValue(GlyphId.BATTERY_3, "87%")
        assertEquals(GlyphId.BATTERY_3, value.glyph)
        assertEquals("87%", value.text)
        assertEquals(value, GlanceValue(GlyphId.BATTERY_3, "87%"))
    }
}
