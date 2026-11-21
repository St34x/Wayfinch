// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class DataAndBatteryRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `read and battery rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `the broker ids are the six of the contract`() {
        val six =
            setOf("clock", "battery.glasses", "battery.phone", "notifications.count", "location.rounded", "link.state")
        assertEquals(six, BrokerIds.ALL)
    }

    @Test
    fun `a periodic module with a fast refresh reports the number`() {
        val errors = validate(VALID.copy(refreshS = 59))
        assertEquals(listOf(ManifestError(ManifestRule.REFRESH_TOO_FAST, "refreshS", "59")), errors)
    }

    companion object {
        private val UNKNOWN = ManifestRule.READ_UNKNOWN
        private val FAST = ManifestRule.REFRESH_TOO_FAST

        @JvmStatic
        fun rows(): List<Arguments> = readRows() + batteryRows()

        private fun readRows(): List<Arguments> =
            BrokerIds.ALL.map { row("read $it", withReads(it)) } +
                listOf(
                    row("no read", withReads()),
                    row("unknown read", withReads("location"), UNKNOWN),
                    row("read in capitals", withReads("Clock"), UNKNOWN),
                    row("read with a space", withReads("clock "), UNKNOWN),
                    row("read that is a prefix", withReads("battery"), UNKNOWN),
                    row("known and unknown read", withReads("clock", "contacts"), UNKNOWN),
                )

        private fun batteryRows(): List<Arguments> {
            val event = VALID.copy(batteryClass = BatteryClass.EVENT)
            return listOf(
                row("periodic at the minimum", VALID.copy(refreshS = 60)),
                row("periodic at an hour", VALID.copy(refreshS = 3600)),
                row("periodic one second under", VALID.copy(refreshS = 59), FAST),
                row("periodic zero", VALID.copy(refreshS = 0), FAST),
                row("periodic negative", VALID.copy(refreshS = -60), FAST),
                row("periodic without refresh", VALID.copy(refreshS = null), ManifestRule.REFRESH_MISSING),
                row("event without refresh", event.copy(refreshS = null)),
                row("event with a short refresh", event.copy(refreshS = 5), ManifestRule.REFRESH_ON_EVENT),
                row("active without refresh", VALID.copy(batteryClass = BatteryClass.ACTIVE, refreshS = null)),
                row("streaming without refresh", VALID.copy(batteryClass = BatteryClass.STREAMING, refreshS = null)),
            )
        }
    }
}
