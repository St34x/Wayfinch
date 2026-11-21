// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.GeometryRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SHELL-CONF: the one rule of the shell rig for the gap between a bar cell and a page box
 * ([ShellRig.dropClippedAtTheBar]), held to rows made by the real [GeometryRules] over planted boxes, so the finding
 * is the one the rig sees on a device. A page that cannot scroll and lies over the bar keeps its NEIGHBOUR_GAP
 * finding; the same finding is dropped while the page can still scroll down; no other kind of finding is ever
 * dropped. The last case is the planted negative of the rule itself: the exemption widened to "always drop" fails
 * the page that cannot scroll (the same assertion run on the widened rule is red).
 */
class ShellRigScrollRuleInstrumentedTest {
    private val cells = setOf("LinearLayout[Home]", "LinearLayout[Settings]")

    private val bar = Box("LinearLayout[Settings]", 270f, 592f, 360f, 640f, Box.Kind.TARGET)
    private val overlapping = Box("ListRow", 16f, 540f, 344f, 600f, Box.Kind.TARGET)
    private val apart = Box("ListRow", 16f, 480f, 344f, 530f, Box.Kind.TARGET)

    private fun gaps(vararg page: Box): List<Finding> =
        GeometryRules
            .check(listOf(bar) + page, 360f, 640f)
            .filter { it.rule == ConformanceRule.NEIGHBOUR_GAP }

    private val others =
        listOf(
            Finding(ConformanceRule.TARGET_SIZE, "ListRow", "40 dp high"),
            Finding(ConformanceRule.MARGIN, "right edge", "12 dp"),
            Finding(ConformanceRule.NEIGHBOUR_GAP, "ListRow / ListRow", "1 dp apart"),
        )

    @Test
    fun aPageThatCannotScrollAndOverlapsTheBarKeepsItsGapFinding() {
        val planted = gaps(overlapping)
        assertEquals("the planted page gives one gap finding: $planted", 1, planted.size)
        val kept = ShellRig.dropClippedAtTheBar(planted + others, cells, scrolls = false)
        assertEquals(planted + others, kept)
    }

    @Test
    fun aPageThatCanStillScrollLosesOnlyTheGapBetweenTheBarAndAPageBox() {
        val planted = gaps(overlapping)
        val kept = ShellRig.dropClippedAtTheBar(planted + others, cells, scrolls = true)
        assertEquals("only the bar-to-page gap goes: $kept", others, kept)
        assertTrue("a gap between two page boxes stays", others.last() in kept)
    }

    @Test
    fun aPageBoxFarFromTheBarGivesNoFindingToDrop() {
        assertEquals(emptyList<Finding>(), gaps(apart))
    }

    @Test
    fun theExemptionWidenedToAlwaysDropWouldFailThePlantedPage() {
        val planted = gaps(overlapping)
        val widened = planted.filterNot { ShellRig.isClippedAtTheBar(it, cells) }
        assertEquals("the widened rule drops the planted finding", emptyList<Finding>(), widened)
        val rule = ShellRig.dropClippedAtTheBar(planted, cells, scrolls = false)
        assertTrue("the rule keeps what the widened one loses", rule.isNotEmpty() && rule != widened)
    }
}
