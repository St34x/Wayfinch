// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EveryRuleReportedTogetherTest {
    private val badHosts = "*.a.com https://a.com a.com:1 a.com/x 192.0.2.4 a.com. a..com A.com localhost".split(' ')

    /**
     * Breaks every rule of [ManifestRule] exactly once, except the three that exclude each other with the periodic
     * rule (one `refreshS` cannot be missing, too fast and on an event module); `requires` names the (badly formed)
     * id itself, twice.
     */
    private val everythingBroken: ModuleManifest =
        VALID.copy(
            id = "Claude",
            version = "one",
            nameKey = "",
            iconKey = "k".repeat(129),
            regions = listOf(Region.SYSTEM),
            input = listOf("stop"),
            networkHosts = badHosts,
            hostReasonKeys = badHosts.associateWith { "k" },
            reads = listOf("contacts"),
            readReasonKeys = mapOf("contacts" to "k"),
            batteryClass = BatteryClass.PERIODIC,
            refreshS = 1,
            permissions = listOf("p"),
            permissionReasonKeys = mapOf("q" to "k"),
            skills = listOf("Bad", "config", "weather", "weather"),
            serverCounterpart = "other",
            attributionUrl = "http://example.com",
            requires = listOf("Claude", "Claude"),
        )

    private val refreshRules =
        setOf(ManifestRule.REFRESH_MISSING, ManifestRule.REFRESH_ON_EVENT, ManifestRule.REFRESH_NOT_POSITIVE)

    /** `GlanceRulesTest` reaches every glance rule; `everythingBroken` keeps `glances` empty. */
    private val glanceRules = ManifestRule.entries.filter { it.name.startsWith("GLANCE_") }.toSet()

    /** [everythingBroken] with a foreign, badly shaped kind twice at 0 s: all glance rules but the class rule. */
    private val glanced: ModuleManifest =
        everythingBroken.copy(glances = listOf(glance("x.Bad", 0), glance("x.Bad", 0)))

    @Test
    fun `glance errors are reported together with every other group, not instead of them`() {
        val expected = ManifestRule.entries.toSet() - refreshRules - ManifestRule.GLANCE_BATTERY_CLASS
        assertEquals(expected, validate(glanced).map { it.rule }.toSet())
    }

    @Test
    fun `an active module with glances adds the class rule to everything else and drops the timer rules`() {
        val active = glanced.copy(batteryClass = BatteryClass.ACTIVE, refreshS = 0)
        val dropped = refreshRules + ManifestRule.REFRESH_TOO_FAST + ManifestRule.GLANCE_BELOW_REFRESH
        val expected = ManifestRule.entries.toSet() - dropped + ManifestRule.REFRESH_NOT_POSITIVE
        assertEquals(expected, validate(active).map { it.rule }.toSet())
    }

    @Test
    fun `a manifest that breaks everything reports every rule there is`() {
        val reported = validate(everythingBroken).map { it.rule }.toSet()
        assertEquals(ManifestRule.entries.toSet() - refreshRules - glanceRules, reported)
    }

    @Test
    fun `the refresh rules that exclude the periodic one are each reported with everything else`() {
        val active = everythingBroken.copy(batteryClass = BatteryClass.ACTIVE, refreshS = 0)
        val cases =
            mapOf(
                ManifestRule.REFRESH_MISSING to everythingBroken.copy(refreshS = null),
                ManifestRule.REFRESH_ON_EVENT to everythingBroken.copy(batteryClass = BatteryClass.EVENT),
                ManifestRule.REFRESH_NOT_POSITIVE to active,
            )
        val others = ManifestRule.entries.toSet() - refreshRules - glanceRules - ManifestRule.REFRESH_TOO_FAST
        for ((rule, manifest) in cases) {
            assertEquals(others + rule, validate(manifest).map { it.rule }.toSet(), "$rule")
        }
    }

    @Test
    fun `nothing is dropped when rules overlap, each rule is reported once per offending entry`() {
        val counts = validate(everythingBroken).groupingBy { it.rule }.eachCount()
        assertEquals((ManifestRule.entries - refreshRules - glanceRules).associateWith { 1 }, counts)
    }

    @Test
    fun `the errors name the field of each rule`() {
        val fields = validate(everythingBroken).associate { it.rule to it.field }
        assertEquals("id", fields[ManifestRule.ID_NOT_NEUTRAL])
        assertEquals("version", fields[ManifestRule.VERSION_NOT_SEMVER])
        assertEquals("regions", fields[ManifestRule.REGION_SYSTEM])
        assertEquals("input", fields[ManifestRule.INPUT_RESERVED])
        assertEquals("reads", fields[ManifestRule.READ_UNKNOWN])
        assertEquals("refreshS", fields[ManifestRule.REFRESH_TOO_FAST])
        assertEquals("permissionReasonKeys", fields[ManifestRule.REASON_UNDECLARED])
        assertEquals("attributionUrl", fields[ManifestRule.ATTRIBUTION_URL_REFUSED])
        assertEquals("requires", fields[ManifestRule.REQUIRES_SELF])
        assertEquals("requires", fields[ManifestRule.REQUIRES_DUPLICATE])
    }

    @Test
    fun `validate answers the same every time and leaves the manifest and its lists alone`() {
        val hosts = mutableListOf("*.a.com", "ok.example.com")
        val requires = mutableListOf("clock", "clock")
        val manifest = everythingBroken.copy(networkHosts = hosts, requires = requires)
        val hostsBefore = hosts.toList()
        val requiresBefore = requires.toList()
        val first = validate(manifest)
        assertEquals(first, validate(manifest))
        assertEquals(hostsBefore, hosts)
        assertEquals(requiresBefore, requires)
    }
}
