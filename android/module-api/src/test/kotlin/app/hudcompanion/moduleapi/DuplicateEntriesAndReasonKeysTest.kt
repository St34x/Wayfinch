// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DuplicateEntriesAndReasonKeysTest {
    private val host = "api.example.com"
    private val permission = "android.permission.ACCESS_COARSE_LOCATION"

    private fun ruleCounts(manifest: ModuleManifest): Map<ManifestRule, Int> =
        validate(manifest).groupingBy { it.rule }.eachCount()

    @Test
    fun `a bad host listed twice is reported twice, and the repeat once`() {
        val manifest = VALID.copy(networkHosts = listOf("*.x.com", "*.x.com"), hostReasonKeys = mapOf("*.x.com" to "k"))
        assertEquals(mapOf(ManifestRule.HOST_WILDCARD to 2, ManifestRule.LIST_DUPLICATE to 1), ruleCounts(manifest))
    }

    @Test
    fun `a good host listed twice breaks only the duplicate rule and needs one reason key`() {
        val errors = validate(VALID.copy(networkHosts = listOf(host, host)))
        assertEquals(listOf(ManifestError(ManifestRule.LIST_DUPLICATE, "networkHosts", host)), errors)
    }

    @Test
    fun `an unknown read listed twice is reported twice, and the repeat once`() {
        val manifest = VALID.copy(reads = listOf("x.y", "x.y"), readReasonKeys = mapOf("x.y" to "k"))
        assertEquals(mapOf(ManifestRule.READ_UNKNOWN to 2, ManifestRule.LIST_DUPLICATE to 1), ruleCounts(manifest))
    }

    @Test
    fun `system declared twice, and a reserved input declared twice`() {
        val system = VALID.copy(regions = listOf(Region.SYSTEM, Region.SYSTEM))
        val twice = mapOf(ManifestRule.REGION_SYSTEM to 1, ManifestRule.LIST_DUPLICATE to 1)
        assertEquals(twice, ruleCounts(system))
        val stops = mapOf(ManifestRule.INPUT_RESERVED to 2, ManifestRule.LIST_DUPLICATE to 1)
        assertEquals(stops, ruleCounts(VALID.copy(input = listOf("stop", "stop"))))
    }

    @Test
    fun `a module required three times gets one duplicate error, and listed regions may not repeat`() {
        val three = VALID.copy(requires = listOf("a1", "a1", "a1"))
        assertEquals(mapOf(ManifestRule.REQUIRES_DUPLICATE to 1), ruleCounts(three))
        val regions = VALID.copy(regions = listOf(Region.FACE, Region.FACE))
        assertEquals(mapOf(ManifestRule.LIST_DUPLICATE to 1), ruleCounts(regions))
    }

    @Test
    fun `a reason key under the wrong spelling is both a missing and an undeclared key, in that order`() {
        val typo = permission.lowercase()
        val manifest = VALID.copy(permissionReasonKeys = mapOf(typo to "k"))
        val expected =
            listOf(
                ManifestError(ManifestRule.REASON_MISSING, "permissionReasonKeys", permission),
                ManifestError(ManifestRule.REASON_UNDECLARED, "permissionReasonKeys", typo),
            )
        assertEquals(expected, validate(manifest))
    }

    @Test
    fun `a host key padded with a space does not count for the host`() {
        val manifest = VALID.copy(hostReasonKeys = mapOf(" $host" to "k"))
        val expected =
            listOf(
                ManifestError(ManifestRule.REASON_MISSING, "hostReasonKeys", host),
                ManifestError(ManifestRule.REASON_UNDECLARED, "hostReasonKeys", " $host"),
            )
        assertEquals(expected, validate(manifest))
    }

    @Test
    fun `a reason key placed in the wrong map is undeclared there and missing where it belongs`() {
        val misplaced = VALID.permissionReasonKeys + (host to "k")
        val manifest = VALID.copy(hostReasonKeys = emptyMap(), permissionReasonKeys = misplaced)
        val expected =
            listOf(
                ManifestError(ManifestRule.REASON_UNDECLARED, "permissionReasonKeys", host),
                ManifestError(ManifestRule.REASON_MISSING, "hostReasonKeys", host),
            )
        assertEquals(expected.sortedBy { it.rule }, validate(manifest).sortedBy { it.rule })
    }

    @Test
    fun `a reason text of blanks is missing, whatever kind of blank`() {
        for (blank in listOf("", " ", "\t", "\n", " \t\n ", "\u00A0", "\u2003")) {
            val manifest = VALID.copy(hostReasonKeys = mapOf(host to blank))
            assertEquals(mapOf(ManifestRule.REASON_MISSING to 1), ruleCounts(manifest), visible(blank))
        }
    }

    @Test
    fun `an unknown read that has a reason key is only an unknown read, and without one it is both`() {
        val withKey = VALID.copy(reads = listOf("contacts"), readReasonKeys = mapOf("contacts" to "k"))
        val without = VALID.copy(reads = listOf("contacts"), readReasonKeys = emptyMap())
        assertEquals(mapOf(ManifestRule.READ_UNKNOWN to 1), ruleCounts(withKey))
        assertEquals(mapOf(ManifestRule.READ_UNKNOWN to 1, ManifestRule.REASON_MISSING to 1), ruleCounts(without))
    }

    @Test
    fun `a bad host without its reason key is both a bad host and a missing key`() {
        val manifest = VALID.copy(networkHosts = listOf("A.com"), hostReasonKeys = emptyMap())
        assertEquals(mapOf(ManifestRule.HOST_FORMAT to 1, ManifestRule.REASON_MISSING to 1), ruleCounts(manifest))
    }
}
