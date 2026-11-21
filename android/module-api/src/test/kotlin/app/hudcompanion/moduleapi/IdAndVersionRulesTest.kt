// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class IdAndVersionRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `id and version rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a valid manifest has no error`() {
        assertEquals(emptyList<ManifestError>(), validate(VALID))
    }

    @Test
    fun `an error names the field and the offending value`() {
        val errors = validate(VALID.copy(id = "Weather"))
        assertEquals(listOf(ManifestError(ManifestRule.ID_FORMAT, "id", "Weather")), errors)
    }

    companion object {
        private val ID_BAD = ManifestRule.ID_FORMAT
        private val NOT_NEUTRAL = ManifestRule.ID_NOT_NEUTRAL
        private val longest = "a" + "b".repeat(31)

        @JvmStatic
        fun rows(): List<Arguments> = idRows() + neutralRows() + versionRows()

        private fun idRows(): List<Arguments> =
            listOf(
                row("id two characters", VALID.copy(id = "ab")),
                row("id 32 characters", VALID.copy(id = longest)),
                row("id with digits and hyphens", VALID.copy(id = "a-b2-c3")),
                row("id one character", VALID.copy(id = "a"), ID_BAD),
                row("id 33 characters", VALID.copy(id = longest + "c"), ID_BAD),
                row("id upper case", VALID.copy(id = "Weather"), ID_BAD),
                row("id starts with a digit", VALID.copy(id = "1clock"), ID_BAD),
                row("id starts with a hyphen", VALID.copy(id = "-clock"), ID_BAD),
                row("id with an underscore", VALID.copy(id = "my_module"), ID_BAD),
                row("id with a space", VALID.copy(id = "my module"), ID_BAD),
                row("id with a dot", VALID.copy(id = "my.module"), ID_BAD),
                row("id empty", VALID.copy(id = ""), ID_BAD),
                row("id with a non-ASCII letter", VALID.copy(id = "wëather"), ID_BAD),
            )

        private fun neutralRows(): List<Arguments> =
            listOf(
                row("id eventually is neutral", VALID.copy(id = "eventually")),
                row("id seven is neutral", VALID.copy(id = "seven")),
                row("id evening-clock is neutral", VALID.copy(id = "evening-clock")),
                row("id on the list", VALID.copy(id = "claude"), ManifestRule.ID_NOT_NEUTRAL),
                row("id desk-clock is neutral", VALID.copy(id = "desk-clock")),
                row("id with a listed last part", VALID.copy(id = "my-hermes"), ManifestRule.ID_NOT_NEUTRAL),
                row("id with a listed middle part", VALID.copy(id = "my-openai-tool"), ManifestRule.ID_NOT_NEUTRAL),
                row("listed id that is also badly formed", VALID.copy(id = "Claude"), ID_BAD, NOT_NEUTRAL),
            )

        private fun versionRows(): List<Arguments> {
            val bad = ManifestRule.VERSION_NOT_SEMVER
            val good =
                listOf("0.0.1", "1.0.0", "10.20.30", "1.2.3-rc.1", "1.2.3-0", "1.2.3+build.5", "1.0.0-alpha.1+b-1")
            val refused =
                listOf("", "1", "1.0", "1.0.0.x", "01.0.0", "1.0.0-", "v1.0.0", "1.0.0-01", "1.0.x", "1.0.0+", " 1.0.0")
            return good.map { row("version $it", VALID.copy(version = it)) } +
                refused.map { row("version '$it'", VALID.copy(version = it), bad) }
        }
    }
}
