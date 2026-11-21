// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RegionRolesTest {
    @Test
    fun `the regions are roles and exactly face main full system in that order`() {
        assertEquals(listOf("FACE", "MAIN", "FULL", "SYSTEM"), Region.entries.map { it.name })
    }

    @Test
    fun `a manifest may declare face and main together and system is still refused`() {
        val ok = validate(VALID.copy(regions = listOf(Region.FACE, Region.MAIN)))
        assertEquals(emptyList<ManifestRule>(), ok.map { it.rule })
        assertEquals(
            listOf(ManifestRule.REGION_SYSTEM),
            validate(VALID.copy(regions = listOf(Region.FACE, Region.SYSTEM))).map { it.rule },
        )
    }
}
