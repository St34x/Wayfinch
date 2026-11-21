// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.ManifestRule.GLANCE_BATTERY_CLASS
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_BELOW_REFRESH
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_INTERVAL_TOO_FAST
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_DUPLICATE
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_FORMAT
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_NAMESPACE
import app.hudcompanion.moduleapi.glance.GlanceClass
import app.hudcompanion.moduleapi.glance.GlanceSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** The glance rules of the manifest: namespace, name shape, duplicates, interval and battery class. */
class GlanceRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `glance rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a manifest without glances grants nothing and breaks no glance rule`() {
        assertEquals(emptyList<GlanceSpec>(), VALID.glances)
        assertEquals(emptyList<ManifestError>(), validate(VALID))
    }

    @Test
    fun `the defaults of a spec ask for the least`() {
        val spec = GlanceSpec(kind = "weather.temperature", nameKey = "k")
        assertEquals(GlanceClass.GLYPH, spec.glanceClass)
        assertEquals(30, spec.minIntervalS)
    }

    @Test
    fun `an active module with a glance is refused with its rule, field and class`() {
        val errors = validate(withGlances(glance()).copy(batteryClass = BatteryClass.ACTIVE, refreshS = 5))
        assertEquals(listOf(ManifestError(GLANCE_BATTERY_CLASS, "batteryClass", "ACTIVE")), errors)
    }

    @Test
    fun `a foreign kind is reported with the kind as its value`() {
        val errors = validate(withGlances(glance("other.value")))
        assertEquals(listOf(ManifestError(GLANCE_KIND_NAMESPACE, "glances", "other.value")), errors)
    }

    @Test
    fun `a spec with a blank or oversized name key is refused with the text rules`() {
        val blank = validate(withGlances(glance(nameKey = " ")))
        assertEquals(listOf(ManifestError(ManifestRule.FIELD_BLANK, "glances.nameKey", " ")), blank)
        val long = ruleSet(withGlances(glance(nameKey = "k".repeat(129))))
        assertEquals(listOf(ManifestRule.FIELD_TOO_LONG), long)
    }

    @Test
    fun `manifests that break every glance rule between them report each of them`() {
        val bad = glance("battery.Bad", 10)
        val streaming = eventModule("battery", bad, bad).copy(batteryClass = BatteryClass.STREAMING)
        val periodic = VALID.copy(refreshS = 600, glances = listOf(glance("weather.x", 40)))
        val reported = (ruleSet(streaming) + ruleSet(periodic)).toSet()
        assertEquals(ManifestRule.entries.filter { it.name.startsWith("GLANCE_") }.toSet(), reported)
    }

    companion object {
        @JvmStatic
        fun rows(): List<Arguments> = namespaceRows() + shapeRows() + intervalRows() + classRows()

        private fun core(
            id: String,
            kind: String,
        ): ModuleManifest = eventModule(id, glance(kind, 30))

        private fun namespaceRows(): List<Arguments> =
            listOf(
                row("own namespace", withGlances(glance("weather.temperature"))),
                row("two kinds of the own namespace", withGlances(glance("weather.a"), glance("weather.b"))),
                row("another module's namespace", withGlances(glance("todo.open")), GLANCE_KIND_NAMESPACE),
                row("core table: dashboard owns battery", core("dashboard", "battery.glasses")),
                row("core table: dashboard owns link", core("dashboard", "link.state")),
                row("core table: dashboard own kind", core("dashboard", "dashboard.x")),
                row("battery is not for weather", withGlances(glance("battery.glasses")), GLANCE_KIND_NAMESPACE),
                row("link is not for weather", withGlances(glance("link.state")), GLANCE_KIND_NAMESPACE),
                row("a module called battery has no battery", core("battery", "battery.x"), GLANCE_KIND_NAMESPACE),
                row("a module called link has no link", core("link", "link.x"), GLANCE_KIND_NAMESPACE),
                row("prefix of the id only", withGlances(glance("weather-x.a")), GLANCE_KIND_NAMESPACE),
                row("upper-case namespace", withGlances(glance("Weather.a")), GLANCE_KIND_NAMESPACE),
            )

        private fun shapeRows(): List<Arguments> =
            listOf(
                row("no dot", withGlances(glance("weather")), GLANCE_KIND_FORMAT),
                row("empty kind", withGlances(glance("")), GLANCE_KIND_FORMAT),
                row("leading dot", withGlances(glance(".temperature")), GLANCE_KIND_FORMAT),
                row("empty name", withGlances(glance("weather.")), GLANCE_KIND_FORMAT),
                row("two dots", withGlances(glance("weather.a.b")), GLANCE_KIND_FORMAT),
                row("upper-case name", withGlances(glance("weather.Temp")), GLANCE_KIND_FORMAT),
                row("name starting with a digit", withGlances(glance("weather.1a")), GLANCE_KIND_FORMAT),
                row("name with an underscore", withGlances(glance("weather.a_b")), GLANCE_KIND_FORMAT),
                row("name with a space", withGlances(glance("weather.a b")), GLANCE_KIND_FORMAT),
                row("name with a hyphen", withGlances(glance("weather.next-alarm"))),
                row("name of 24 characters", withGlances(glance("weather.a" + "b".repeat(23)))),
                row("name of 25 characters", withGlances(glance("weather.a" + "b".repeat(24))), GLANCE_KIND_FORMAT),
                row("same kind twice", withGlances(glance("weather.a"), glance("weather.a")), GLANCE_KIND_DUPLICATE),
                row("same kind three times", thrice(), GLANCE_KIND_DUPLICATE),
                row("kinds differing in case", differingInCase(), GLANCE_KIND_FORMAT),
            )

        private fun differingInCase(): ModuleManifest = withGlances(glance("weather.a"), glance("weather.A"))

        private fun thrice(): ModuleManifest =
            withGlances(glance("weather.a"), glance("weather.a"), glance("weather.a"))

        private fun intervalRows(): List<Arguments> =
            listOf(
                row("periodic: equal to refreshS", withGlances(glance(minIntervalS = 3600))),
                row("periodic: above refreshS", withGlances(glance(minIntervalS = 7200))),
                row("periodic: one below refreshS", withGlances(glance(minIntervalS = 3599)), GLANCE_BELOW_REFRESH),
                row("periodic: 29 s", periodic(29), GLANCE_INTERVAL_TOO_FAST, GLANCE_BELOW_REFRESH),
                row("periodic 60: 30 s is below refreshS", periodic60(30), GLANCE_BELOW_REFRESH),
                row("periodic 60: 60 s", periodic60(60)),
                row("event: 30 s", eventModule("weather", glance(minIntervalS = 30))),
                row("event: 29 s", eventModule("weather", glance(minIntervalS = 29)), GLANCE_INTERVAL_TOO_FAST),
                row("event: 0 s", eventModule("weather", glance(minIntervalS = 0)), GLANCE_INTERVAL_TOO_FAST),
                row("event: negative", eventModule("weather", glance(minIntervalS = -1)), GLANCE_INTERVAL_TOO_FAST),
                row("event: Int.MIN_VALUE", event(Int.MIN_VALUE), GLANCE_INTERVAL_TOO_FAST),
                row("event: Int.MAX_VALUE", event(Int.MAX_VALUE)),
                row("periodic without refreshS: only the refresh rule", noRefresh(), ManifestRule.REFRESH_MISSING),
            )

        private fun periodic(minIntervalS: Int): ModuleManifest = withGlances(glance(minIntervalS = minIntervalS))

        private fun event(secs: Int): ModuleManifest = eventModule("weather", glance(minIntervalS = secs))

        private fun noRefresh(): ModuleManifest = withGlances(glance(minIntervalS = 30)).copy(refreshS = null)

        private fun classRows(): List<Arguments> =
            listOf(
                row("event with glances", eventModule("weather", glance(minIntervalS = 30))),
                row("periodic with glances", withGlances(glance())),
                row("active with a glance", active(BatteryClass.ACTIVE, glance()), GLANCE_BATTERY_CLASS),
                row("streaming with a glance", active(BatteryClass.STREAMING, glance()), GLANCE_BATTERY_CLASS),
                row("active with three glances: one error", activeThree(), GLANCE_BATTERY_CLASS),
                row("active without glances", VALID.copy(batteryClass = BatteryClass.ACTIVE, refreshS = 5)),
                row("streaming without glances", VALID.copy(batteryClass = BatteryClass.STREAMING, refreshS = null)),
            )

        private fun activeThree(): ModuleManifest =
            active(BatteryClass.ACTIVE, glance("weather.a"), glance("weather.b"), glance("weather.c"))

        private fun periodic60(minIntervalS: Int): ModuleManifest =
            withGlances(glance(minIntervalS = minIntervalS)).copy(refreshS = 60)

        private fun active(
            batteryClass: BatteryClass,
            vararg glances: GlanceSpec,
        ): ModuleManifest = withGlances(*glances).copy(batteryClass = batteryClass, refreshS = 5)
    }
}
