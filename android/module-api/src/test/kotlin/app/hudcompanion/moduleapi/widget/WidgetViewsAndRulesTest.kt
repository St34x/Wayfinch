// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.ManifestRule
import app.hudcompanion.moduleapi.VALID
import app.hudcompanion.moduleapi.fake.FakeWidget
import app.hudcompanion.moduleapi.ruleSet
import app.hudcompanion.moduleapi.validate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The widget rows of the manifest, and the card and full views a widget supplies. */
class WidgetViewsAndRulesTest {
    private fun rows(count: Int) = List(count) { "row $it" }

    @Test
    fun `a manifest declares no widget by default and the existing rules do not change`() {
        assertNull(VALID.widget)
        assertFalse(declaresWidget(VALID))
        assertEquals(emptyList<ManifestRule>(), ruleSet(VALID))
    }

    @Test
    fun `a manifest with a widget and a name key is valid`() {
        assertTrue(declaresWidget(widgetModule("todo")))
        assertEquals(emptyList<ManifestRule>(), ruleSet(widgetModule("todo")))
    }

    @Test
    fun `a blank widget name key is refused with its field`() {
        val errors = validate(widgetModule("todo", nameKey = "  "))
        assertEquals(listOf(ManifestRule.FIELD_BLANK), errors.map { it.rule })
        assertEquals("widget.nameKey", errors.single().field)
    }

    @Test
    fun `a widget name key over 128 characters is refused, and 128 is not`() {
        assertEquals(emptyList<ManifestRule>(), ruleSet(widgetModule("todo", "k".repeat(128))))
        val errors = validate(widgetModule("todo", "k".repeat(129)))
        assertEquals(listOf(ManifestRule.FIELD_TOO_LONG), errors.map { it.rule })
        assertEquals(128, errors.single().value.length)
    }

    @Test
    fun `a widget rule is reported together with the other rules`() {
        val both = widgetModule("todo", nameKey = "").copy(version = "one")
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER, ManifestRule.FIELD_BLANK).sorted(), ruleSet(both))
    }

    @Test
    fun `a card shows at most the lines of its layout and never more than eight`() {
        val view = CardView(rows(20))
        assertEquals(rows(3), view.shown(3))
        assertEquals(rows(8), view.shown(8))
        assertEquals(rows(8), view.shown(9))
        assertEquals(rows(8), view.shown(Int.MAX_VALUE))
        assertEquals(emptyList<String>(), view.shown(0))
        assertEquals(emptyList<String>(), view.shown(-5))
        assertEquals(rows(2), CardView(rows(2)).shown(5))
        assertEquals(emptyList<String>(), CardView(emptyList()).shown(3))
    }

    @Test
    fun `a full view of 40 rows is kept whole and one past the cap is cut`() {
        assertEquals(rows(40), FullView(rows(40)).shown())
        assertEquals(MAX_FULL_ROWS, FullView(rows(MAX_FULL_ROWS + 1)).shown().size)
        assertEquals(emptyList<String>(), FullView(emptyList()).shown())
    }

    @Test
    fun `the fake widget supplies both views and records the card heights`() {
        val widget = FakeWidget(rows(4), rows(40))
        assertEquals(rows(4), widget.card(3).rows)
        assertEquals(rows(40), widget.full().rows)
        widget.card(5)
        assertEquals(listOf(3, 5), widget.cardCalls)
    }
}
