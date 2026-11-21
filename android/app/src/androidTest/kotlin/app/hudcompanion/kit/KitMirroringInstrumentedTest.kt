// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.graphics.Bitmap
import android.view.View
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Break attempts on mirroring: in a right-to-left layout the back arrow points right and the "on" thumb of a switch
 * sits at the start side of its track. Both are read from screenshot pixels, first in the left-to-right control.
 */
class KitMirroringInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)

    // The pixel `back` (1.5 dp cells, glyph origin 12 dp on the 48 dp button): the shaft is cell row 7 (glyph y 10.5 dp
    // on), so the probes sit at y 18 dp (glyph y 6, cell rows 3-4): the head only, left x 8, mirrored x 16.
    private val arrowLeft = DpPoint(20f, 18f)
    private val arrowRight = DpPoint(28f, 18f)
    private val thumbEnd = DpPoint(36f, 7f) // the "on" thumb in the right half of the 52 x 32 dp track
    private val thumbStart = DpPoint(16f, 7f)

    private fun ink(
        shot: Bitmap,
        view: View,
        at: DpPoint,
        background: Int,
    ) = pages.hasInk(shot, view, at, background)

    private fun showSwitchPage() =
        pages.show(Viewport.SMALL) { a, s ->
            val card = Card(a, s)
            card.addRow(switchRowOf(a, s, "Link").also { it.checked = true })
            PageFrame(a, s, "Settings", {}).also { it.addBlock(card) }
        }

    @Test
    fun inRightToLeftTheBackArrowPointsRight() {
        val (activity, page) = showSwitchPage()
        val background = KitStyle(activity).background
        val back = checkNotNull(page.appBar.backButton)
        var shot = pages.screenshot()
        assertTrue("control: the arrow head is left", ink(shot, back, arrowLeft, background))
        assertFalse("control: no arrow head right", ink(shot, back, arrowRight, background))
        pages.change { page.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        shot = pages.screenshot()
        assertTrue("RTL: the arrow head is not mirrored", ink(shot, back, arrowRight, background))
    }

    @Test
    fun inRightToLeftTheOnThumbSitsAtTheStartOfTheTrack() {
        val (activity, page) = showSwitchPage()
        val accent = KitStyle(activity).accent
        val track = checkNotNull(page.allSwitchRows().single().switchView)
        var shot = pages.screenshot()
        assertTrue("control: the thumb is right", ink(shot, track, thumbEnd, accent))
        assertFalse("control: no thumb left", ink(shot, track, thumbStart, accent))
        pages.change { page.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        shot = pages.screenshot()
        assertTrue("RTL: the on thumb is not mirrored", ink(shot, track, thumbStart, accent))
    }
}
