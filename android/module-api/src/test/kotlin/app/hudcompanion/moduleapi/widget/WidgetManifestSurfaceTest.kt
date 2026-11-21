// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.BatteryClass
import app.hudcompanion.moduleapi.ManifestRule
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.VALID
import app.hudcompanion.moduleapi.ruleSet
import app.hudcompanion.moduleapi.validate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** The one manifest row the widget surface adds, and that it adds no right and changes no other rule. */
class WidgetManifestSurfaceTest {
    private val spec = WidgetSpec("widget_key")

    private val bare =
        ModuleManifest(
            id = "notes",
            version = "1.0.0",
            nameKey = "n",
            summaryKey = "s",
            iconKey = "i",
            category = "information",
        )

    @ParameterizedTest(name = "name key [{0}] is blank")
    @ValueSource(strings = ["", " ", "\t", "\n", " \t\r\n ", "\u00a0", "\u2003"])
    fun `a blank name key is one FIELD_BLANK error on widget nameKey`(key: String) {
        val errors = validate(widgetModule("todo", nameKey = key))
        assertEquals(listOf(ManifestRule.FIELD_BLANK), errors.map { it.rule })
        assertEquals("widget.nameKey", errors.single().field)
        assertEquals(key, errors.single().value)
    }

    @ParameterizedTest(name = "name key of {0} characters")
    @ValueSource(ints = [1, 2, 64, 127, 128])
    fun `a name key up to 128 characters is valid`(length: Int) {
        assertEquals(emptyList<ManifestRule>(), ruleSet(widgetModule("todo", "k".repeat(length))))
    }

    @ParameterizedTest(name = "name key of {0} characters")
    @ValueSource(ints = [129, 130, 1_000, 10_000, 1_000_000])
    fun `a longer name key is one FIELD_TOO_LONG error with the value cut to 128`(length: Int) {
        val errors = validate(widgetModule("todo", "k".repeat(length)))
        assertEquals(listOf(ManifestRule.FIELD_TOO_LONG), errors.map { it.rule })
        assertEquals("widget.nameKey", errors.single().field)
        assertEquals("k".repeat(128), errors.single().value)
    }

    @Test
    fun `a name key of spaces over 128 characters is both blank and too long`() {
        val errors = validate(widgetModule("todo", " ".repeat(129)))
        assertEquals(listOf(ManifestRule.FIELD_BLANK, ManifestRule.FIELD_TOO_LONG), errors.map { it.rule })
        assertTrue(errors.all { it.field == "widget.nameKey" && it.value.length == 128 })
    }

    @Test
    fun `the length of a name key counts characters, so 64 pairs fit and 65 do not`() {
        val pair = "\uD83D\uDE00"
        assertEquals(emptyList<ManifestRule>(), ruleSet(widgetModule("todo", pair.repeat(64))))
        assertEquals(listOf(ManifestRule.FIELD_TOO_LONG), ruleSet(widgetModule("todo", pair.repeat(65))))
    }

    @Test
    fun `a manifest that declares only the widget surface is valid and asks for nothing`() {
        val m = bare.copy(widget = spec)
        assertEquals(emptyList<ManifestRule>(), ruleSet(m))
        assertTrue(declaresWidget(m))
        assertEquals(emptyList<String>(), m.permissions + m.reads + m.networkHosts + m.input + m.requires)
        assertEquals(emptyList<Region>(), m.regions)
        assertEquals(BatteryClass.EVENT, m.batteryClass)
        assertNull(m.refreshS)
    }

    @Test
    fun `the surface is declared by the field alone, and a copy without it declares none`() {
        assertFalse(declaresWidget(bare))
        assertFalse(declaresWidget(VALID))
        assertTrue(declaresWidget(bare.copy(widget = WidgetSpec(""))))
        assertFalse(declaresWidget(bare.copy(widget = spec).copy(widget = null)))
    }

    @Test
    fun `a manifest with no widget gets the same errors as before whatever else is wrong`() {
        val broken =
            VALID.copy(
                id = "Not A Good Id",
                version = "one",
                regions = listOf(Region.SYSTEM),
                input = listOf("back"),
                networkHosts = listOf("*.example.com"),
                reads = listOf("not.a.read"),
                nameKey = " ",
            )
        assertTrue(validate(broken).isNotEmpty())
        assertEquals(validate(broken), validate(broken.copy(widget = spec)))
        assertEquals(validate(VALID), validate(VALID.copy(widget = spec)))
    }

    @Test
    fun `a widget adds no rule to any battery class and refresh combination`() {
        BatteryClass.entries.forEach { clazz ->
            listOf(null, 0, 59, 60, 3_600).forEach { refresh ->
                val m = bare.copy(batteryClass = clazz, refreshS = refresh)
                assertEquals(ruleSet(m), ruleSet(m.copy(widget = spec)), "$clazz $refresh")
            }
        }
    }

    @Test
    fun `a blank name key is reported together with every other broken rule`() {
        val m = widgetModule("todo", nameKey = "").copy(version = "one", iconKey = "")
        val expected = listOf(ManifestRule.VERSION_NOT_SEMVER, ManifestRule.FIELD_BLANK, ManifestRule.FIELD_BLANK)
        assertEquals(expected.sorted(), ruleSet(m))
        val blankFields = validate(m).filter { it.rule == ManifestRule.FIELD_BLANK }.map { it.field }
        assertEquals(setOf("iconKey", "widget.nameKey"), blankFields.toSet())
    }
}
