// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** `version` is capped (64 characters, 9 digits per number) before any pattern runs, so no text overflows a stack. */
class VersionLimitsTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `version rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `no version made of many parts throws, at any length`() {
        for (count in listOf(1, 10, 100, 1_000, 10_000, 200_000)) {
            for (tail in listOf("", "!", ".")) {
                val pre = "1.0.0-" + "a.".repeat(count) + "a" + tail
                val build = "1.0.0+" + "a.".repeat(count) + "a" + tail
                val valid = pre.length <= 64 && tail.isEmpty()
                val expected = if (valid) emptyList() else listOf(ManifestRule.VERSION_NOT_SEMVER)
                assertEquals(expected, ruleSet(VALID.copy(version = pre)), "pre $count '$tail'")
                assertEquals(expected, ruleSet(VALID.copy(version = build)), "build $count '$tail'")
            }
        }
    }

    companion object {
        private val BAD = ManifestRule.VERSION_NOT_SEMVER

        private fun version(text: String): Arguments =
            row("version of ${text.length} characters", VALID.copy(version = text))

        @JvmStatic
        fun rows(): List<Arguments> =
            listOf(
                version("1.0.0-" + "a".repeat(58)),
                row("version of 65 characters", VALID.copy(version = "1.0.0-" + "a".repeat(59)), BAD),
                row("version of a million characters", VALID.copy(version = "1.0.0-" + "a".repeat(1_000_000)), BAD),
                version("123456789.123456789.123456789"),
                row("major of ten digits", VALID.copy(version = "1234567890.0.0"), BAD),
                row("minor of ten digits", VALID.copy(version = "1.1234567890.0"), BAD),
                row("patch of ten digits", VALID.copy(version = "1.0.1234567890"), BAD),
                row("fifty-digit major", VALID.copy(version = "9".repeat(50) + ".0.0"), BAD),
                row("a million digits", VALID.copy(version = "1".repeat(1_000_000) + ".0.0"), BAD),
                row("not an ip-like literal: four numbers", VALID.copy(version = "1.0.0.x"), BAD),
            )
    }
}
