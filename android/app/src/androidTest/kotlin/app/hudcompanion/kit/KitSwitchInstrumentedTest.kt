// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.KitSwitch
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The kit's one switch on its own, off and on, in a page of the test: its size (52 x 32 dp), the two states drawn in
 * the token colours, what TalkBack reads, and a screenshot of both states (`T1380SHOT` lines in logcat).
 */
class KitSwitchInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val harness = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun show(viewport: Viewport): Pair<KitStyle, List<KitSwitch>> {
        var style: KitStyle? = null
        val (_, page) =
            pages.show(viewport) { a, s ->
                style = s
                val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                repeat(2) { row.addView(KitSwitch(a, s).also { it.on = row.childCount == 1 }) }
                PageFrame(a, s, "Switch", null).also { it.addBlock(row) }
            }
        return checkNotNull(style) to page.all<KitSwitch>()
    }

    private fun nodeOf(view: View): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = null
        instrumentation.runOnMainSync { node = view.createAccessibilityNodeInfo() }
        return checkNotNull(node)
    }

    @Test
    fun theSwitchIs52By32DpAtEveryViewportAndIsNoTargetOfItsOwn() {
        for (viewport in listOf(Viewport.REFERENCE, Viewport.SMALL_200)) {
            val (_, switches) = show(viewport)
            assertEquals(2, switches.size)
            switches.forEach {
                KitChecks.near("switch width", it.boundsDp().width(), 52f)
                KitChecks.near("switch height", it.boundsDp().height(), 32f)
                assertFalse("the switch is a target of its own", it.isClickable)
            }
        }
    }

    @Test
    fun offIsTheSurfaceVariantTrackAndOnIsTheAccentTrack() {
        val (style, switches) = show(Viewport.REFERENCE)
        val (off, on) = switches
        KitChecks.pixelIs(off, TRACK_PROBE_DP, MIDDLE_DP, style.surfaceVariant)
        KitChecks.pixelIs(on, TRACK_PROBE_DP, MIDDLE_DP, style.accent)
        harness.shoot("kit-switch-light-${Viewport.REFERENCE.label}", logcat = true)
    }

    @Test
    fun aLoneSwitchIsReadAsASwitchWithItsState() {
        val (_, switches) = show(Viewport.REFERENCE)
        val (off, on) = switches
        val spokenOff = nodeOf(off)
        assertEquals("android.widget.Switch", spokenOff.className.toString())
        assertTrue(spokenOff.isCheckable)
        assertFalse(spokenOff.isChecked)
        assertTrue("the switch that is on is not checked", nodeOf(on).isChecked)
        pages.change { off.on = true }
        assertTrue("the node does not follow the state", nodeOf(off).isChecked)
        assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, off.importantForAccessibility)
    }

    private companion object {
        const val TRACK_PROBE_DP = 5f // inside the track, left of both thumbs and the 2 dp edge
        const val MIDDLE_DP = 16f
    }
}
