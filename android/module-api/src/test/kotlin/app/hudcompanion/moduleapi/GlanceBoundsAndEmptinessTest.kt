// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.BatteryClass.ACTIVE
import app.hudcompanion.moduleapi.BatteryClass.EVENT
import app.hudcompanion.moduleapi.BatteryClass.PERIODIC
import app.hudcompanion.moduleapi.BatteryClass.STREAMING
import app.hudcompanion.moduleapi.ManifestRule.FIELD_BLANK
import app.hudcompanion.moduleapi.ManifestRule.FIELD_TOO_LONG
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_BATTERY_CLASS
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_BELOW_REFRESH
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_INTERVAL_TOO_FAST
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_DUPLICATE
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_FORMAT
import app.hudcompanion.moduleapi.ManifestRule.REFRESH_MISSING
import app.hudcompanion.moduleapi.ManifestRule.REFRESH_ON_EVENT
import app.hudcompanion.moduleapi.ManifestRule.REFRESH_TOO_FAST
import app.hudcompanion.moduleapi.glance.GlanceClass
import app.hudcompanion.moduleapi.glance.GlanceSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

private val TOO_FAST = GLANCE_INTERVAL_TOO_FAST

/** The refresh boundary, empty and oversized glance input, and a manifest with very many glances. */
class GlanceBoundsAndEmptinessTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `a glance beside a refresh at the boundary breaks exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `an empty glance list breaks no glance rule for any battery class`() {
        for (batteryClass in BatteryClass.entries) {
            val refresh = if (batteryClass == EVENT) null else 3600
            val rules = ruleSet(VALID.copy(batteryClass = batteryClass, refreshS = refresh))
            assertEquals(emptyList<ManifestRule>(), rules.filter { it.name.startsWith("GLANCE_") }, "$batteryClass")
        }
    }

    @Test
    fun `a spec of empty strings is refused for its kind and its name key and nothing throws`() {
        val spec = GlanceSpec(kind = "", glanceClass = GlanceClass.GLYPH, nameKey = "", minIntervalS = 30)
        val errors = validate(eventModule("weather").copy(glances = listOf(spec)))
        assertEquals(listOf(GLANCE_KIND_FORMAT, FIELD_BLANK), errors.map { it.rule })
        assertEquals("glances.nameKey", errors.last().field)
    }

    @Test
    fun `a name key of 128 characters is accepted and one of 129 is too long`() {
        assertEquals(emptyList<ManifestRule>(), ruleSet(withGlances(glance(nameKey = "k".repeat(128)))))
        assertEquals(listOf(FIELD_TOO_LONG), ruleSet(withGlances(glance(nameKey = "k".repeat(129)))))
    }

    @Test
    fun `a name key of line breaks and tabs is blank`() {
        assertEquals(listOf(FIELD_BLANK), ruleSet(withGlances(glance(nameKey = " \t\n\r"))))
    }

    @Test
    fun `a kind and a name key of a million characters give short error values`() {
        val huge = "w".repeat(1_000_000)
        val errors = validate(withGlances(glance("weather.$huge", nameKey = huge)))
        assertEquals(listOf(GLANCE_KIND_FORMAT, FIELD_TOO_LONG), errors.map { it.rule })
        assertTrue(errors.all { it.value.length <= 128 })
        val dots = validate(withGlances(glance("w" + ".".repeat(1_000_000))))
        assertTrue(dots.all { it.value.length <= 128 })
        assertTrue(GLANCE_KIND_FORMAT in dots.map { it.rule })
    }

    @Test
    fun `five hundred distinct own kinds are valid`() {
        val glances = (0 until 500).map { glance("weather.g$it") }
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(glances = glances)))
    }

    @Test
    fun `five thousand copies of one slow glance report the duplicate once`() {
        val errors = validate(VALID.copy(glances = List(5000) { glance("weather.a", 10) }))
        assertEquals(1, errors.count { it.rule == GLANCE_KIND_DUPLICATE })
        val rules = setOf(GLANCE_INTERVAL_TOO_FAST, GLANCE_BELOW_REFRESH, GLANCE_KIND_DUPLICATE)
        assertEquals(rules, errors.map { it.rule }.toSet())
    }

    @Test
    fun `two kinds each declared twice report two duplicates in any order of the list`() {
        val glances = listOf(glance("weather.a"), glance("weather.b"), glance("weather.a"), glance("weather.b"))
        val forward = validate(VALID.copy(glances = glances))
        val backward = validate(VALID.copy(glances = glances.reversed()))
        assertEquals(listOf(GLANCE_KIND_DUPLICATE, GLANCE_KIND_DUPLICATE), forward.map { it.rule })
        assertEquals(forward.map { it.value }.toSet(), backward.map { it.value }.toSet())
    }

    @Test
    fun `the same manifest gives the same errors in the same order every time`() {
        val glances = listOf(glance("x.Bad", 1), glance("weather.a", 5), glance("weather.a", 5))
        val manifest = VALID.copy(glances = glances)
        assertEquals(validate(manifest), validate(manifest))
    }

    companion object {
        private fun beside(
            batteryClass: BatteryClass,
            refreshS: Int?,
            interval: Int,
        ): ModuleManifest {
            val spec = glance(minIntervalS = interval)
            return VALID.copy(batteryClass = batteryClass, refreshS = refreshS, glances = listOf(spec))
        }

        @JvmStatic
        fun rows(): List<Arguments> = periodicRows() + otherClassRows()

        private fun periodicRows(): List<Arguments> =
            listOf(
                row("periodic refresh 29, glance 30", beside(PERIODIC, 29, 30), REFRESH_TOO_FAST),
                row("periodic refresh 30, glance 30", beside(PERIODIC, 30, 30), REFRESH_TOO_FAST),
                row("periodic refresh 31, glance 30", beside(PERIODIC, 31, 30), REFRESH_TOO_FAST, GLANCE_BELOW_REFRESH),
                row("periodic refresh 59, glance 59", beside(PERIODIC, 59, 59), REFRESH_TOO_FAST),
                row("periodic refresh 60, glance 59", beside(PERIODIC, 60, 59), GLANCE_BELOW_REFRESH),
                row("periodic no refresh, glance 29", beside(PERIODIC, null, 29), REFRESH_MISSING, TOO_FAST),
            )

        private fun otherClassRows(): List<Arguments> =
            listOf(
                row("event, refresh 30, glance 30", beside(EVENT, 30, 30), REFRESH_ON_EVENT),
                row("event, refresh 3600, glance 30", beside(EVENT, 3600, 30), REFRESH_ON_EVENT),
                row("active, refresh 5000, glance 30", beside(ACTIVE, 5000, 30), GLANCE_BATTERY_CLASS),
                row("streaming, no refresh, glance 29", beside(STREAMING, null, 29), GLANCE_BATTERY_CLASS, TOO_FAST),
            )
    }
}
