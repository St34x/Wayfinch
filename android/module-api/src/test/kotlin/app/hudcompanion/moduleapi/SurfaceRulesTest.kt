// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class SurfaceRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `region and input rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `the reserved inputs are the card answers, push to talk and stop`() {
        assertEquals(setOf("card-answer", "push-to-talk", "stop"), ReservedInput.entries.map { it.wire }.toSet())
    }

    @Test
    fun `a reserved input is reported once per entry with its text`() {
        val errors = validate(VALID.copy(input = listOf("tap", " Stop ", "push-to-talk")))
        val values = errors.filter { it.rule == ManifestRule.INPUT_RESERVED }.map { it.value }
        assertEquals(listOf(" Stop ", "push-to-talk"), values)
    }

    companion object {
        private val SYSTEM = ManifestRule.REGION_SYSTEM
        private val RESERVED = ManifestRule.INPUT_RESERVED

        @JvmStatic
        fun rows(): List<Arguments> =
            listOf(
                row("no region", VALID.copy(regions = emptyList())),
                row("face", VALID.copy(regions = listOf(Region.FACE))),
                row("main", VALID.copy(regions = listOf(Region.MAIN))),
                row("full", VALID.copy(regions = listOf(Region.FULL))),
                row("all three declared", VALID.copy(regions = listOf(Region.FACE, Region.MAIN, Region.FULL))),
                row("system", VALID.copy(regions = listOf(Region.SYSTEM)), SYSTEM),
                row("face and system", VALID.copy(regions = listOf(Region.FACE, Region.SYSTEM)), SYSTEM),
                row("no input", VALID.copy(input = emptyList())),
                row("ordinary inputs", VALID.copy(input = listOf("tap", "scroll-up", "double-tap"))),
                row("input stop", VALID.copy(input = listOf("stop")), RESERVED),
                row("input card answer", VALID.copy(input = listOf("card-answer")), RESERVED),
                row("input push to talk", VALID.copy(input = listOf("push-to-talk")), RESERVED),
                row("input stop in capitals", VALID.copy(input = listOf("STOP")), RESERVED),
                row("input stop with spaces", VALID.copy(input = listOf(" stop ")), RESERVED),
                row("ordinary and reserved", VALID.copy(input = listOf("tap", "stop")), RESERVED),
                row("input that only contains stop", VALID.copy(input = listOf("stopwatch"))),
            )
    }
}
