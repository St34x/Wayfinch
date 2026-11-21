// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class RefreshBoundaryAndReservedInputTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `refresh and reserved input rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `the refresh error carries the offending number, and the word null when there is none`() {
        val values = listOf(59, 0, -1, Int.MIN_VALUE, null).map { validate(VALID.copy(refreshS = it)).single().value }
        assertEquals(listOf("59", "0", "-1", Int.MIN_VALUE.toString(), "null"), values)
    }

    @Test
    fun `every reserved input is refused once in each spelling of case and blank padding`() {
        for (reserved in ReservedInput.entries) {
            val wire = reserved.wire
            val spellings =
                listOf(
                    wire,
                    wire.uppercase(),
                    wire.replaceFirstChar { it.uppercase() },
                    "\t$wire\n",
                    "\u00A0$wire\u2007",
                )
            for (spelling in spellings) {
                val errors = validate(VALID.copy(input = listOf("tap", spelling)))
                val expected = listOf(ManifestError(ManifestRule.INPUT_RESERVED, "input", spelling))
                assertEquals(expected, errors, visible(spelling))
            }
        }
    }

    @Test
    fun `a reserved input hidden behind the Kelvin sign for k is still refused`() {
        val sneaky = "push-to-tal\u212A"
        assertEquals(listOf(ManifestRule.INPUT_RESERVED), ruleSet(VALID.copy(input = listOf(sneaky))))
    }

    companion object {
        private val FAST = ManifestRule.REFRESH_TOO_FAST

        private fun periodic(refreshS: Int?): ModuleManifest =
            VALID.copy(batteryClass = BatteryClass.PERIODIC, refreshS = refreshS)

        @JvmStatic
        fun rows(): List<Arguments> =
            listOf(
                row("periodic 59", periodic(59), FAST),
                row("periodic 60", periodic(60)),
                row("periodic 61", periodic(61)),
                row("periodic 1", periodic(1), FAST),
                row("periodic 0", periodic(0), FAST),
                row("periodic -1", periodic(-1), FAST),
                row("periodic -60", periodic(-60), FAST),
                row("periodic Int.MIN_VALUE", periodic(Int.MIN_VALUE), FAST),
                row("periodic Int.MAX_VALUE", periodic(Int.MAX_VALUE)),
                row("periodic without a number", periodic(null), ManifestRule.REFRESH_MISSING),
                row("active 59 is not a periodic rule", VALID.copy(batteryClass = BatteryClass.ACTIVE, refreshS = 59)),
                row("stop with a suffix is allowed", VALID.copy(input = listOf("stop-all", "stopped", "pre-stop"))),
                row("card answer with a suffix is allowed", VALID.copy(input = listOf("card-answer-1", "card"))),
                row("push to talk cut short is allowed", VALID.copy(input = listOf("push-to", "push", "talk"))),
            )
    }
}
