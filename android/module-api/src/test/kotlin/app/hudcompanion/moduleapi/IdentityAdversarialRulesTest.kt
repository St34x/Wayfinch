// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class IdentityAdversarialRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `adversarial id and version rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    companion object {
        private fun badIds(vararg texts: String): List<Arguments> =
            texts.flatMap { it.split(' ') }.map {
                row("id '${visible(it)}' is ID_FORMAT", VALID.copy(id = it), ManifestRule.ID_FORMAT)
            }

        private fun badVersions(vararg texts: String): List<Arguments> =
            texts.flatMap { it.split(' ') }.map {
                row("version '${visible(it)}'", VALID.copy(version = it), ManifestRule.VERSION_NOT_SEMVER)
            }

        private fun goodVersions(text: String): List<Arguments> =
            text.split(' ').map { row("version '$it' is semver", VALID.copy(version = it)) }

        @JvmStatic
        fun rows(): List<Arguments> = listOf(idRows(), spacedIdRows(), spacedVersionRows(), versionRows()).flatten()

        private fun idRows(): List<Arguments> =
            badIds(
                "weather\n weather\t WEATHER \u0000ab ab\u0000 weather/../x ../weather weather;x weather%20x",
                "w\u0435ather cl\u0430ude \uFF57eather wea\u200Bther \u212Aid \u0130nternal weather\u2028x",
                "\uD83D\uDE00ab ab\u0301 weather\u00A0 \u00A0weather",
            )

        /** Ids with a blank character that a word list cannot hold, and an over-long id. */
        private fun spacedIdRows(): List<Arguments> =
            listOf(" weather", "weather ", " weather ", "wea ther", "a".repeat(10_000)).map {
                row("id '${visible(it).take(40)}' is ID_FORMAT", VALID.copy(id = it), ManifestRule.ID_FORMAT)
            }

        private fun spacedVersionRows(): List<Arguments> =
            listOf("1.0.0 ", "1. 0.0", "1.0.0 -alpha", "1.0.0- alpha", "1 .0.0").map {
                row("version '$it'", VALID.copy(version = it), ManifestRule.VERSION_NOT_SEMVER)
            }

        private fun versionRows(): List<Arguments> =
            listOf(
                goodVersions("0.0.0 1.0.0+001 1.0.0-alpha-1 1.0.0-0A 1.0.0-- 1.0.0-x.7.z.92"),
                goodVersions("1.0.0-rc.1+build.5 1.0.0+-"),
                badVersions(
                    "1.0.0\n 1.0.0\t 1.0.0\u0000 \uFF11.\uFF10.\uFF10 \u0661.0.0 1.0.0-alpha..1 1.0.0-alpha.",
                    "1.0.0-.alpha 1.0.0+a..b 1.0.0-alpha_1 1.0.0-\u00E9 1.0.0+\u00E9 1.0.0-rc.01 -1.0.0 1.-1.0",
                    "1..0 .1.0 1.0.0. 0x1.0.0 1.0.0+a_b 1.0.0-alpha+ 1.0.0++a 1.0.0-+a",
                ),
            ).flatten()
    }
}
