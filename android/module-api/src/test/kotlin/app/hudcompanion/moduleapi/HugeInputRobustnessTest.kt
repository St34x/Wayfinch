// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import java.time.Duration

/** `validate` is a pure function over data: whatever the text, it returns errors and never throws or hangs. */
class HugeInputRobustnessTest {
    private val limit = Duration.ofSeconds(30)

    private fun rulesWithin(manifest: ModuleManifest): List<ManifestRule> {
        var rules = emptyList<ManifestRule>()
        assertTimeout(limit, Executable { rules = ruleSet(manifest) })
        return rules
    }

    @Test
    fun `a version of a hundred thousand pre-release parts is refused as too long, without an error`() {
        val version = "1.0.0-" + "a.".repeat(100_000) + "a"
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER), rulesWithin(VALID.copy(version = version)))
    }

    @Test
    fun `a version of a hundred thousand pre-release parts with a bad end is refused without an error`() {
        val version = "1.0.0-" + "a.".repeat(100_000) + "!"
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER), rulesWithin(VALID.copy(version = version)))
    }

    @Test
    fun `a version of a hundred thousand build parts is refused as too long, without an error`() {
        val version = "1.0.0+" + "a.".repeat(100_000) + "a"
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER), rulesWithin(VALID.copy(version = version)))
    }

    @Test
    fun `a version with a million digits is refused as too long, without an error`() {
        val version = "1".repeat(1_000_000) + ".0.0"
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER), rulesWithin(VALID.copy(version = version)))
    }

    @Test
    fun `a version with a million hyphens in the pre-release is judged without an error`() {
        val version = "1.0.0-" + "-".repeat(1_000_000) + "!"
        assertEquals(listOf(ManifestRule.VERSION_NOT_SEMVER), rulesWithin(VALID.copy(version = version)))
    }

    @Test
    fun `an id of a million characters is refused as badly formed`() {
        assertEquals(listOf(ManifestRule.ID_FORMAT), rulesWithin(VALID.copy(id = "a".repeat(1_000_000))))
    }

    @Test
    fun `a million-character id made of listed parts is refused without an error`() {
        val id = "even-".repeat(200_000)
        val expected = listOf(ManifestRule.ID_FORMAT, ManifestRule.ID_NOT_NEUTRAL).sorted()
        assertEquals(expected, rulesWithin(VALID.copy(id = id)))
    }

    @Test
    fun `a thousand reserved inputs and a thousand requires are all judged`() {
        val inputs = List(1_000) { "stop" }
        val requires = List(1_000) { "clock" }
        val rules = rulesWithin(VALID.copy(input = inputs, requires = requires))
        val repeated = listOf(ManifestRule.REQUIRES_DUPLICATE, ManifestRule.LIST_DUPLICATE)
        val expected = List(1_000) { ManifestRule.INPUT_RESERVED } + repeated
        assertEquals(expected, rules.sorted())
    }
}
