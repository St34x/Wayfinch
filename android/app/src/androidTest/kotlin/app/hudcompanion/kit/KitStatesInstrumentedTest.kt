// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.KitSwitch
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SectionHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Break attempts on the states of the kit: the whole switch row as a target (every edge, repeated taps), the
 * accessibility nodes TalkBack reads, a disabled row, the keyboard focus ring and a right-to-left layout.
 */
class KitStatesInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun cardPage(
        a: Activity,
        s: KitStyle,
        back: Boolean = false,
        fill: (PageFrame, Card) -> Unit,
    ): PageFrame {
        val card = Card(a, s)
        val page = PageFrame(a, s, "Settings", if (back) ({}) else null)
        fill(page, card)
        page.addBlock(card)
        return page
    }

    private fun switchPage(
        a: Activity,
        s: KitStyle,
    ) = cardPage(a, s) { _, card -> card.addRow(switchRowOf(a, s, "Link")) }

    private fun nodeOf(view: View): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = null
        instrumentation.runOnMainSync { node = view.createAccessibilityNodeInfo() }
        return checkNotNull(node)
    }

    @Test
    fun everyEdgeOfTheSwitchRowTogglesItOnceAndTheCardPaddingDoesNot() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> switchPage(a, s) }
        val row = page.allSwitchRows().single()
        var changes = 0
        row.onChange = { changes += 1 }
        listOf(0.5f to 1f, 150f to 36f, 322f to 36f, 347f to 71f).forEach { (x, y) ->
            val before = row.checked
            pages.tap(row, x, y)
            Thread.sleep(400)
            assertNotEquals("a tap at $x, $y dp of the row did not toggle it", before, row.checked)
        }
        assertEquals(4, changes)
        val before = row.checked
        pages.tap(row, -8f, 36f) // the card's padding, left of the row
        Thread.sleep(400)
        assertEquals("a tap on the card padding toggled the switch", before, row.checked)
        assertEquals(4, changes)
    }

    @Test
    fun elevenQuickTapsLeaveTheSwitchOnWithTheSummaryAndTheCallbackInStep() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> switchPage(a, s) }
        val row = page.allSwitchRows().single()
        var changes = 0
        row.onChange = { changes += 1 }
        repeat(11) {
            pages.tap(row, 150f)
            Thread.sleep(60)
        }
        Thread.sleep(500)
        assertTrue("an odd number of taps leaves the switch on", row.checked)
        assertEquals("On", row.summaryView?.text.toString())
        assertEquals(11, changes)
    }

    @Test
    fun theSwitchRowIsAnnouncedAsACheckableSwitchWithItsStateAndTheDecorationIsHidden() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> switchPage(a, s) }
        val row = page.allSwitchRows().single()
        val off = nodeOf(row)
        assertEquals("android.widget.Switch", off.className.toString())
        assertTrue(off.isCheckable && off.isClickable && off.isEnabled)
        assertFalse("unchecked at rest", off.isChecked)
        val spoken = row.all<TextView>().map { it.text.toString() }
        assertEquals(listOf("Link", "Off"), spoken)
        pages.tap(row, 150f)
        Thread.sleep(400)
        assertTrue("the node follows the state", nodeOf(row).isChecked)
        assertEquals(listOf("Link", "On"), row.all<TextView>().map { it.text.toString() })
        val hidden = setOf("GlyphView", "KitSwitch")
        row.allViews().filter { it.javaClass.simpleName in hidden || it is ImageView }.forEach {
            assertEquals(
                "${it.javaClass.simpleName} is read out",
                View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                it.importantForAccessibility,
            )
        }
    }

    @Test
    fun theBackButtonIsNamedAndTheTitlesAreHeadings() {
        val (_, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                cardPage(a, s, back = true) { p, card ->
                    p.addSection("Connection")
                    card.addRow(ListRow(a, s, RowContent("Row")))
                }
            }
        val back = checkNotNull(page.appBar.backButton)
        assertFalse("the back button has no name", back.contentDescription.isNullOrBlank())
        assertTrue(nodeOf(back).isClickable)
        assertTrue("the app bar title is a heading", nodeOf(page.appBar.titleView).isHeading)
        assertTrue("the section header is a heading", nodeOf(page.all<SectionHeader>().single()).isHeading)
    }

    @Test
    fun aDisabledSwitchRowIgnoresATapAndIsAnnouncedAsDisabled() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> switchPage(a, s) }
        val row = page.allSwitchRows().single()
        var changes = 0
        row.onChange = { changes += 1 }
        pages.change { row.isEnabled = false }
        pages.tap(row, 150f)
        Thread.sleep(400)
        assertFalse("a disabled switch row toggled", row.checked)
        assertEquals(0, changes)
        assertFalse("TalkBack is not told it is disabled", nodeOf(row).isEnabled)
    }

    @Test
    fun aLockedBareSwitchIsAnnouncedAsDisabled() {
        val (_, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                PageFrame(a, s, "Switch", null).also { it.addBlock(KitSwitch(a, s).also { sw -> sw.on = true }) }
            }
        val bare = page.all<KitSwitch>().single()
        assertTrue("an unlocked bare switch is announced as enabled", nodeOf(bare).isEnabled)
        pages.change { bare.locked = true }
        val node = nodeOf(bare)
        assertFalse("TalkBack is not told a locked bare switch is disabled", node.isEnabled)
        assertTrue("a locked bare switch keeps its state", node.isChecked)
    }

    @Test
    fun aDisabledSwitchRowIsDimmedTo38Percent() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> switchPage(a, s) }
        val row = page.allSwitchRows().single()
        pages.change { row.isEnabled = false }
        val alpha = row.alpha * Color.alpha(row.titleView.currentTextColor) / 255f
        assertEquals("content opacity of a disabled row", 0.38f, alpha, 0.03f)
    }

    @Test
    fun aFocusedRowShowsA2DpAccentRing() {
        val (activity, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                cardPage(a, s) { _, card ->
                    card.addRow(ListRow(a, s, RowContent("Row")).also { it.setOnClickListener { } })
                }
            }
        val row = page.all<ListRow>().single()
        pages.change {
            row.isFocusableInTouchMode = true
            row.requestFocus()
        }
        assertTrue("the row has no keyboard focus", row.hasFocus())
        val accent = KitStyle(activity).accent
        val found = pages.countPixels(pages.screenshot(), row, accent, marginDp = 3)
        assertTrue("no accent pixel around the focused row ($found)", found > 20)
    }

    private fun rtlPage(
        a: Activity,
        s: KitStyle,
    ) = cardPage(a, s, back = true) { p, card ->
        p.addSection("Connection")
        val server = ListRow(a, s, RowContent("Server", trailing = RowTrailing.Chevron))
        card.addRow(server.also { it.setOnClickListener { } })
        card.addRow(switchRowOf(a, s, "Link").also { it.checked = true })
    }

    @Test
    fun inRightToLeftTheEdgesAreMirrored() {
        val (_, page) = pages.show(Viewport.SMALL) { a, s -> rtlPage(a, s) }
        pages.change { page.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val width = Viewport.SMALL.widthDp
        val back = checkNotNull(page.appBar.backButton).boundsDp()
        val titleView = page.appBar.titleView
        KitChecks.near("back button, from the right edge", width - back.right, 4f)
        KitChecks.near("title, from the right edge", width - titleView.boundsDp().right, 56f)
        val chevron = checkNotNull(page.all<ListRow>().first().chevronView).boundsDp()
        KitChecks.near("chevron, from the left edge", chevron.left, 32f)
        val switchRow = page.allSwitchRows().single()
        KitChecks.near("switch track, from the left edge", checkNotNull(switchRow.switchView).boundsDp().left, 32f)
    }

    @Test
    fun inRightToLeftTheSectionHeaderKeepsItsInsetAtItsStart() {
        val (_, page) = pages.show(Viewport.SMALL) { a, s -> rtlPage(a, s) }
        pages.change { page.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val header = page.all<SectionHeader>().single()
        KitChecks.near("section header inset at its start", header.dp(header.paddingStart), 16f)
    }
}
