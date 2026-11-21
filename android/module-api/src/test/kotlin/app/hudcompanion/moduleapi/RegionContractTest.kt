// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.File

class RegionContractTest {
    private val systemError = ManifestError(ManifestRule.REGION_SYSTEM, "regions", "system")

    @Test
    fun `the enum has four roles in a fixed order and no side name`() {
        assertEquals(listOf(Region.FACE, Region.MAIN, Region.FULL, Region.SYSTEM), Region.entries)
        assertEquals(listOf(0, 1, 2, 3), Region.entries.map { it.ordinal })
        for (old in listOf("LEFT", "RIGHT", "left", "face", "Face")) {
            assertThrows(IllegalArgumentException::class.java) { Region.valueOf(old) }
        }
    }

    @ParameterizedTest
    @EnumSource(Region::class, names = ["FACE", "MAIN", "FULL"])
    fun `a role other than system is accepted alone`(region: Region) {
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(regions = listOf(region))))
    }

    @Test
    fun `no declared region and every role but system together are accepted`() {
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(regions = emptyList())))
        val all = listOf(Region.FACE, Region.MAIN, Region.FULL)
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(regions = all)))
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(regions = all.reversed())))
    }

    @Test
    fun `system is refused alone and at the first middle and last place`() {
        val lists =
            listOf(
                listOf(Region.SYSTEM),
                listOf(Region.SYSTEM, Region.FACE, Region.MAIN),
                listOf(Region.FACE, Region.SYSTEM, Region.MAIN),
                listOf(Region.FACE, Region.MAIN, Region.FULL, Region.SYSTEM),
            )
        for (regions in lists) {
            assertEquals(listOf(systemError), validate(VALID.copy(regions = regions)), regions.toString())
        }
    }

    @Test
    fun `a role named twice is a duplicate and system twice is still refused`() {
        val twice = validate(VALID.copy(regions = listOf(Region.MAIN, Region.MAIN))).map { it.rule }
        assertEquals(listOf(ManifestRule.LIST_DUPLICATE), twice)
        val rules = validate(VALID.copy(regions = listOf(Region.SYSTEM, Region.SYSTEM))).map { it.rule }
        assertTrue(ManifestRule.REGION_SYSTEM in rules, rules.toString())
    }

    @Test
    fun `no source of the module names a region by side`() {
        val roots = listOf(File("src/main"), File("src/test")).filter { it.isDirectory }
        assertTrue(roots.isNotEmpty(), "the module sources are found from ${File(".").absolutePath}")
        val old = Regex("Region\\s*\\.\\s*(LE" + "FT|RIG" + "HT)\\b")
        val hits =
            roots
                .flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
                .filter { old.containsMatchIn(it.readText()) }
        assertEquals(emptyList<File>(), hits)
    }
}
