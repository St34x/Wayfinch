// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** Skill namespaces (format, the core's two, duplicates) and the server counterpart (same id or none). */
class SkillAndCounterpartRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `skill and counterpart rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `the namespaces of the core are config and module`() {
        assertEquals(setOf("config", "module"), RESERVED_SKILLS)
    }

    @Test
    fun `a reserved skill is reported with its name, once per entry`() {
        val errors = validate(VALID.copy(skills = listOf("weather", "module", "config")))
        val expected =
            listOf(
                ManifestError(ManifestRule.SKILL_RESERVED, "skills", "module"),
                ManifestError(ManifestRule.SKILL_RESERVED, "skills", "config"),
            )
        assertEquals(expected, errors)
    }

    @Test
    fun `a counterpart that names another module reports the field and the name`() {
        val errors = validate(VALID.copy(serverCounterpart = "meeting"))
        val error = ManifestError(ManifestRule.SERVER_COUNTERPART_MISMATCH, "serverCounterpart", "meeting")
        assertEquals(listOf(error), errors)
    }

    companion object {
        private fun skills(vararg names: String): ModuleManifest = VALID.copy(skills = names.toList())

        @JvmStatic
        fun rows(): List<Arguments> = skillRows() + counterpartRows()

        private fun skillRows(): List<Arguments> {
            val format = ManifestRule.SKILL_FORMAT
            val reserved = ManifestRule.SKILL_RESERVED
            val duplicate = ManifestRule.LIST_DUPLICATE
            return listOf(
                row("no skill", skills()),
                row("one skill", skills("weather")),
                row("a skill with a hyphen and digits", skills("notify-2")),
                row("two different skills", skills("weather", "forecast")),
                row("config", skills("config"), reserved),
                row("module", skills("module"), reserved),
                row("a skill that only starts like a reserved one", skills("modules", "configs", "module-x")),
                row("Module in capitals is a format error", skills("Module"), format),
                row("empty skill", skills(""), format),
                row("one-letter skill", skills("a"), format),
                row("skill with a dot", skills("config.read"), format),
                row("skill with a space", skills("my skill"), format),
                row("skill starting with a digit", skills("1skill"), format),
                row("skill of 33 characters", skills("a" + "b".repeat(32)), format),
                row("skill of 32 characters", skills("a" + "b".repeat(31))),
                row("skill of a million characters", skills("a".repeat(1_000_000)), format),
                row("the same skill twice", skills("weather", "weather"), duplicate),
                row("a reserved skill twice", skills("module", "module"), reserved, reserved, duplicate),
            )
        }

        private fun counterpartRows(): List<Arguments> =
            listOf(
                row("no counterpart", VALID.copy(serverCounterpart = null)),
                row("counterpart with the module's own id", VALID.copy(serverCounterpart = "weather")),
                row("counterpart of another module", VALID.copy(serverCounterpart = "meeting"), counterpartRule),
                row("empty counterpart", VALID.copy(serverCounterpart = ""), counterpartRule),
                row("counterpart in capitals", VALID.copy(serverCounterpart = "Weather"), counterpartRule),
                row("counterpart with a space", VALID.copy(serverCounterpart = "weather "), counterpartRule),
            )

        private val counterpartRule = ManifestRule.SERVER_COUNTERPART_MISMATCH
    }
}
