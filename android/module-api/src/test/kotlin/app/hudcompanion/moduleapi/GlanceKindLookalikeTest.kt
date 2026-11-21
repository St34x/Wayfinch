// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_DUPLICATE
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_FORMAT
import app.hudcompanion.moduleapi.ManifestRule.GLANCE_KIND_NAMESPACE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

private val NAMESPACE = GLANCE_KIND_NAMESPACE

/** Kinds that look like an allowed one (prefix tricks, look-alike letters, control characters) are refused. */
class GlanceKindLookalikeTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `a look-alike kind breaks exactly the expected glance rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a module with a badly formed id is refused for the id and its own prefix is not a second glance error`() {
        val bad = VALID.copy(id = "w\u00EBather", glances = listOf(glance("w\u00EBther.a")))
        assertEquals(listOf(GLANCE_KIND_NAMESPACE), ruleSet(bad).filter { it.name.startsWith("GLANCE_") })
        val same = VALID.copy(id = "w\u00EBather", glances = listOf(glance("w\u00EBather.a")))
        assertEquals(emptyList<ManifestRule>(), ruleSet(same).filter { it.name.startsWith("GLANCE_") })
        assertTrue(ManifestRule.ID_FORMAT in ruleSet(same))
    }

    @Test
    fun `a Cyrillic look-alike of dashboard does not own the core namespaces`() {
        val module = eventModule("d\u0430shboard", glance("battery.level", 30))
        assertTrue(GLANCE_KIND_NAMESPACE in ruleSet(module))
        assertTrue(ManifestRule.ID_FORMAT in ruleSet(module))
    }

    @Test
    fun `a kind may be 57 characters for a 32 character id and one more is refused`() {
        val id = "a" + "b".repeat(31)
        val name = "c" + "d".repeat(23)
        val fits = VALID.copy(id = id, glances = listOf(glance("$id.$name")))
        assertEquals(emptyList<ManifestRule>(), ruleSet(fits).filter { it.name.startsWith("GLANCE_") })
        assertEquals(57, "$id.$name".length)
        val tooLong = VALID.copy(id = id + "e", glances = listOf(glance("${id}e.$name")))
        assertEquals(listOf(GLANCE_KIND_FORMAT), ruleSet(tooLong).filter { it.name.startsWith("GLANCE_") })
    }

    @Test
    fun `kinds that differ only by a trailing control character are two kinds and both are malformed`() {
        val kinds = listOf(glance("weather.a"), glance("weather.a\n"), glance("weather.a\u0000"))
        assertEquals(listOf(GLANCE_KIND_FORMAT, GLANCE_KIND_FORMAT), ruleSet(withGlances(*kinds.toTypedArray())))
    }

    @Test
    fun `an identical malformed kind twice reports the duplicate once and the format twice`() {
        val twice = withGlances(glance("weather.A"), glance("weather.A"))
        assertEquals(listOf(GLANCE_KIND_FORMAT, GLANCE_KIND_FORMAT, GLANCE_KIND_DUPLICATE), ruleSet(twice))
    }

    companion object {
        private fun refused(
            kind: String,
            vararg rules: ManifestRule,
        ): Arguments = row("kind '${kind.replace("\n", "\\n")}'", withGlances(glance(kind)), *rules)

        @JvmStatic
        fun rows(): List<Arguments> = prefixRows() + lookalikeRows() + controlRows() + coreRows()

        private fun prefixRows(): List<Arguments> =
            listOf(
                refused("weatherx.a", GLANCE_KIND_NAMESPACE),
                refused("weathe.a", GLANCE_KIND_NAMESPACE),
                refused("weather-.a", GLANCE_KIND_NAMESPACE),
                refused("w.a", GLANCE_KIND_NAMESPACE),
                refused(" weather.a", GLANCE_KIND_NAMESPACE),
                refused("weather .a", GLANCE_KIND_NAMESPACE),
                refused("WEATHER.a", GLANCE_KIND_NAMESPACE),
                refused("dashboard.a", GLANCE_KIND_NAMESPACE),
                refused("weather..a", GLANCE_KIND_FORMAT),
                refused("weather.a.", GLANCE_KIND_FORMAT),
                refused("weather.battery.level", GLANCE_KIND_FORMAT),
                refused("Weather.Bad", GLANCE_KIND_FORMAT, GLANCE_KIND_NAMESPACE),
                refused("other.value.x", GLANCE_KIND_FORMAT, GLANCE_KIND_NAMESPACE),
                refused("weather.battery"),
            )

        private fun lookalikeRows(): List<Arguments> =
            listOf(
                refused("w\u0435ather.a", GLANCE_KIND_NAMESPACE),
                refused("\uFF57eather.a", GLANCE_KIND_NAMESPACE),
                refused("weather\u200B.a", GLANCE_KIND_NAMESPACE),
                refused("weather.\u0430", GLANCE_KIND_FORMAT),
                refused("weather.\u00E9", GLANCE_KIND_FORMAT),
                refused("weather.a\u0301", GLANCE_KIND_FORMAT),
                refused("weather.\u0661", GLANCE_KIND_FORMAT),
                refused("weather.a\uD83D\uDE00", GLANCE_KIND_FORMAT),
            )

        private fun controlRows(): List<Arguments> =
            listOf(
                refused("weather.a\n", GLANCE_KIND_FORMAT),
                refused("weather.a\r\n", GLANCE_KIND_FORMAT),
                refused("weather.a\u0000", GLANCE_KIND_FORMAT),
                refused("weather.a ", GLANCE_KIND_FORMAT),
                refused("weather.\ta", GLANCE_KIND_FORMAT),
                refused("   ", GLANCE_KIND_FORMAT),
                refused(".", GLANCE_KIND_FORMAT),
                refused("\u0000", GLANCE_KIND_FORMAT),
            )

        private fun coreRows(): List<Arguments> =
            listOf(
                core("Battery.a", GLANCE_KIND_NAMESPACE),
                core("batteryy.a", GLANCE_KIND_NAMESPACE),
                core("linkx.a", GLANCE_KIND_NAMESPACE),
                core("battery.a\n", GLANCE_KIND_FORMAT),
                core("link.a.b", GLANCE_KIND_FORMAT),
                core("dashboard.battery"),
                row("dashboard-x gets no battery", eventModule("dashboard-x", glance("battery.a", 30)), NAMESPACE),
                row("dashboard: both", eventModule("dashboard", glance("battery.a", 30), glance("link.b", 30))),
            )

        private fun core(
            kind: String,
            vararg rules: ManifestRule,
        ): Arguments {
            val name = "dashboard: ${kind.replace("\n", "\\n")}"
            return row(name, eventModule("dashboard", glance(kind, 30)), *rules)
        }
    }
}
