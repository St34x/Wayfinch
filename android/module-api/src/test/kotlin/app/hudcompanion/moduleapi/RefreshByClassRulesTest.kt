// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** `refreshS` must agree with `batteryClass`: no timer for `EVENT`, a minute at least for `PERIODIC`, positive else. */
class RefreshByClassRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `refresh rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a missing number on a periodic module is its own rule and keeps the field name`() {
        val errors = validate(VALID.copy(refreshS = null))
        assertEquals(listOf(ManifestError(ManifestRule.REFRESH_MISSING, "refreshS", "null")), errors)
    }

    @Test
    fun `a number on an event module is reported with the number`() {
        val errors = validate(VALID.copy(batteryClass = BatteryClass.EVENT, refreshS = 5))
        assertEquals(listOf(ManifestError(ManifestRule.REFRESH_ON_EVENT, "refreshS", "5")), errors)
    }

    companion object {
        private fun of(
            batteryClass: BatteryClass,
            refreshS: Int?,
        ): ModuleManifest = VALID.copy(batteryClass = batteryClass, refreshS = refreshS)

        @JvmStatic
        fun rows(): List<Arguments> = eventRows() + periodicRows() + activeRows()

        private fun eventRows(): List<Arguments> =
            listOf(
                row("event without a number", of(BatteryClass.EVENT, null)),
                row("event with 5", of(BatteryClass.EVENT, 5), ManifestRule.REFRESH_ON_EVENT),
                row("event with 3600", of(BatteryClass.EVENT, 3600), ManifestRule.REFRESH_ON_EVENT),
                row("event with 0", of(BatteryClass.EVENT, 0), ManifestRule.REFRESH_ON_EVENT),
                row("event with -5", of(BatteryClass.EVENT, -5), ManifestRule.REFRESH_ON_EVENT),
            )

        private fun periodicRows(): List<Arguments> =
            listOf(
                row("periodic without a number", of(BatteryClass.PERIODIC, null), ManifestRule.REFRESH_MISSING),
                row("periodic 59", of(BatteryClass.PERIODIC, 59), ManifestRule.REFRESH_TOO_FAST),
                row("periodic 0", of(BatteryClass.PERIODIC, 0), ManifestRule.REFRESH_TOO_FAST),
                row("periodic 60", of(BatteryClass.PERIODIC, 60)),
            )

        private fun activeRows(): List<Arguments> =
            listOf(BatteryClass.ACTIVE, BatteryClass.STREAMING).flatMap { c ->
                listOf(
                    row("$c without a number", of(c, null)),
                    row("$c with 1", of(c, 1)),
                    row("$c with 5", of(c, 5)),
                    row("$c with 3600", of(c, 3600)),
                    row("$c with 0", of(c, 0), ManifestRule.REFRESH_NOT_POSITIVE),
                    row("$c with -1", of(c, -1), ManifestRule.REFRESH_NOT_POSITIVE),
                    row("$c with Int.MIN_VALUE", of(c, Int.MIN_VALUE), ManifestRule.REFRESH_NOT_POSITIVE),
                )
            }
    }
}
