// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The geometry rules on hand-made boxes (no screen): each rule has a box that breaks it and a box exactly on the
 * limit that does not. 412 x 915 dp is the window.
 */
class GeometryRulesInstrumentedTest {
    /** [edges] = left, top, right, bottom in dp. */
    private fun target(
        name: String,
        vararg edges: Float,
    ) = Box(name, edges[0], edges[1], edges[2], edges[3], Box.Kind.TARGET)

    private fun check(vararg boxes: Box): List<Finding> = GeometryRules.check(boxes.toList(), W, H)

    private val full = target("full", 16f, 100f, 396f, 148f)

    @Test
    fun aScreenOnTheLimitsHasNoFinding() {
        val second = target("second", 16f, 156f, 396f, 204f) // 48 high, 8 below the first
        assertEquals(emptyList<Finding>(), check(full, second))
    }

    @Test
    fun aTargetUnder48dpHighIsReported() {
        val found = check(target("short", 16f, 100f, 396f, 140f))
        assertEquals(listOf(ConformanceRule.TARGET_SIZE), found.map { it.rule })
        assertTrue(found.single().detail, "380 x 40" in found.single().detail)
    }

    @Test
    fun aTargetUnder48dpWideIsReported() {
        val found = check(target("narrow", 16f, 100f, 396f, 148f), target("icon", 16f, 200f, 56f, 248f))
        assertTrue(found.any { it.rule == ConformanceRule.TARGET_SIZE && it.subject == "icon" })
    }

    @Test
    fun twoTargetsGluedTogetherAreReported() {
        val found = check(full, target("glued", 16f, 148f, 396f, 196f))
        assertEquals(listOf(ConformanceRule.NEIGHBOUR_GAP), found.map { it.rule })
    }

    @Test
    fun twoTargetsLessThan8dpApartAreReportedAndExactly8dpPass() {
        assertEquals(
            listOf(ConformanceRule.NEIGHBOUR_GAP),
            check(full, target("near", 16f, 154f, 396f, 202f)).map { it.rule },
        )
        assertEquals(emptyList<Finding>(), check(full, target("ok", 16f, 156f, 396f, 204f)))
    }

    @Test
    fun targetsBesideEachOtherNeedTheGapToo() {
        val left = target("left", 16f, 100f, 200f, 148f)
        assertEquals(
            listOf(ConformanceRule.NEIGHBOUR_GAP),
            check(left, target("right", 204f, 100f, 396f, 148f)).map {
                it.rule
            },
        )
        assertEquals(emptyList<Finding>(), check(left, target("right", 208f, 100f, 396f, 148f)))
    }

    @Test
    fun aTargetInsideAnotherIsNotItsNeighbour() {
        val row = target("row", 16f, 100f, 396f, 172f)
        val switch = target("switch", 332f, 112f, 384f, 160f)
        assertEquals(emptyList<Finding>(), check(row, switch))
    }

    @Test
    fun aMarginOtherThan16dpIsReportedOnTheSideThatDiffers() {
        val found = check(target("wide", 24f, 100f, 396f, 148f))
        assertEquals(listOf(ConformanceRule.MARGIN), found.map { it.rule })
        assertEquals("left edge", found.single().subject)
        assertEquals(listOf("right edge"), check(target("wide", 16f, 100f, 388f, 148f)).map { it.subject })
        assertEquals(emptyList<Finding>(), check(target("rounded", 16.5f, 100f, 395.5f, 148f)))
    }

    @Test
    fun anElementOutsideTheWindowIsReportedUnlessAScrollContainerHoldsIt() {
        val below = target("below", 16f, 900f, 396f, 948f)
        assertEquals(listOf(ConformanceRule.OFF_SCREEN), check(full, below).map { it.rule })
        assertEquals(emptyList<Finding>(), check(full, below.copy(scrolls = true)))
    }

    @Test
    fun aCutTextIsReported() {
        val found = check(full, Box("label", 16f, 160f, 396f, 170f, Box.Kind.TEXT, textCut = true))
        assertEquals(listOf(ConformanceRule.TEXT_CUT), found.map { it.rule })
    }

    private companion object {
        const val W = 412f
        const val H = 915f
    }
}
