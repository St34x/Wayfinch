// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Space
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters
import kotlin.math.abs

/**
 * The agent chip and its strip on the Assistant tab (the chip loop of 2026-11-22): exactly one of the two shows; a tap
 * swaps the chip for the strip in the chip's band with the active name centred; the strip loops from three agents on,
 * holds two names without a loop, never draws a name twice; it spans the chat as the input does and a tap on any shown
 * name picks it (the operator's amendment of 2026-11-22); Back and an outside tap close it unchanged; a new agent list
 * keeps the active one centred; the keyboard and
 * the typed text stay; TalkBack steps round the loop; with animations off nothing runs on. The methods run by name and
 * the last one only waits, so the `acl-shot` lines stay readable on the build host until the poll has them.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AgentChipLoopInstrumentedTest {
    private val display = DisplayRig()
    private val rig = AgentChipLoopRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.shell.kit)

    private fun visible(view: View): Boolean = rig.shell.onMain { view.visibility == View.VISIBLE }

    private fun said(chip: KitAgentChip): String = rig.shell.onMain { chip.contentDescription.toString() }

    private fun open(chip: KitAgentChip) = rig.tapMiddle(chip)

    @Test
    fun aTapSwapsTheChipForTheStripInItsBandWithTheActiveNameCentred() {
        val page = rig.mount(FIVE, forward = 2)
        val chip = rig.chip(page.activity)
        val entry = rig.field(page.activity)
        assertTrue(visible(chip))
        assertFalse(visible(chip.strip))
        val band = rig.bounds(chip)
        val fieldBefore = rig.bounds(entry)
        val sendBefore = rig.bounds(rig.send(page.activity))
        rig.shot(page.screen.root, "chip-dark")
        open(chip)
        assertTrue("the strip is shown", visible(chip.strip))
        assertEquals("the chip is hidden, its space kept", View.INVISIBLE, rig.shell.onMain { chip.visibility })
        val strip = rig.bounds(chip.strip)
        val d = chip.resources.displayMetrics.density
        assertEquals(band.top, strip.top)
        assertEquals(band.bottom, strip.bottom)
        assertEquals(band.right, strip.right)
        val screenWidth = chip.resources.displayMetrics.widthPixels
        assertTrue("right margin ${screenWidth - strip.right}", abs(screenWidth - strip.right - MARGIN_DP * d) <= 1f)
        assertEquals("the strip spans the chat as the input does", fieldBefore.left, strip.left)
        assertEquals(fieldBefore.right, strip.right)
        val list = rig.bounds(rig.list(page.activity))
        assertTrue("the list ends at ${list.bottom}, the strip starts at ${strip.top}", list.bottom <= strip.top)
        val centred = rig.centred(chip)
        assertEquals("Cedar", centred.text.toString())
        assertTrue(abs(rig.bounds(centred).exactCenterX() - strip.exactCenterX()) <= 1f)
        assertEquals(fieldBefore, rig.bounds(entry))
        assertEquals(sendBefore, rig.bounds(rig.send(page.activity)))
        rig.shot(page.screen.root, "open-dark")
    }

    @Test
    fun aFingerDownDraggedOffTheChipOpensNothing() {
        val page = rig.mount(FIVE)
        val chip = rig.chip(page.activity)
        val at = rig.bounds(chip)
        val d = chip.resources.displayMetrics.density
        rig.drag(at.exactCenterX() to at.exactCenterY(), -AWAY_DP * d to -AWAY_DP * d, GAP_MS, 0)
        assertFalse(visible(chip.strip))
        assertTrue(visible(chip))
        assertEquals("Agent, Alpha, 1 of 5", said(chip))
    }

    @Test
    fun theStripLoopsBothWaysAndNeverDrawsANameTwice() {
        val page = rig.mount(FIVE, forward = 4)
        val chip = rig.chip(page.activity)
        open(chip)
        assertEquals("Ember", rig.centred(chip).text.toString())
        rig.turn(chip, 1)
        assertEquals("past the last comes the first", "Alpha", rig.centred(chip).text.toString())
        rig.tapMiddle(rig.centred(chip))
        rig.shot(page.screen.root, "picked-first-dark")
        open(chip)
        rig.shot(page.screen.root, "seam-dark")
        rig.turn(chip, -1)
        assertEquals("before the first comes the last", "Ember", rig.centred(chip).text.toString())
        var at = FIVE.indexOf("Ember")
        repeat(STEP_RUNS) {
            rig.turn(chip, RUN_STEPS)
            at = (at + RUN_STEPS).mod(FIVE.size)
            assertEquals(FIVE[at], rig.centred(chip).text.toString())
            assertEquals(rig.names(chip).size, rig.names(chip).toSet().size)
        }
        repeat(STEP_RUNS * 2) {
            rig.turn(chip, -RUN_STEPS)
            at = (at - RUN_STEPS).mod(FIVE.size)
            assertEquals(FIVE[at], rig.centred(chip).text.toString())
        }
        val three = rig.swap(page, FIVE.take(3))
        val small = rig.chip(three.activity)
        open(small)
        assertEquals(listOf("Cedar", "Alpha", "Birch"), rig.names(small))
        rig.shot(three.screen.root, "three-dark")
    }

    @Test
    fun aTapOnAnyShownNamePicksItAndClosesToTheChip() {
        val page = rig.mount(FIVE)
        val chip = rig.chip(page.activity)
        val picks = mutableListOf<Int>()
        val owners = rig.shell.onMain { chip.onPick }
        rig.shell.onMain {
            chip.onPick = { index ->
                picks += index
                owners(index)
            }
        }
        open(chip)
        rig.tapMiddle(rig.shell.onMain { chip.strip.all<TextView>() }.single { it.text.toString() == "Birch" })
        assertFalse("a tap on a neighbour picks it and closes", visible(chip.strip))
        assertTrue(visible(chip))
        assertEquals("Agent, Birch, 2 of 5", said(chip))
        val label = rig.field(page.activity).labelView
        assertEquals("Message Birch", rig.shell.onMain { label.text.toString() })
        open(chip)
        rig.tapMiddle(rig.shell.onMain { chip.strip.all<TextView>() }.single { it.text.toString() == "Delta" })
        assertFalse("a tap two names away picks it too", visible(chip.strip))
        assertEquals("Agent, Delta, 4 of 5", said(chip))
        open(chip)
        rig.tapMiddle(rig.centred(chip))
        assertFalse("a tap on the centred name closes", visible(chip.strip))
        assertEquals("Agent, Delta, 4 of 5", said(chip))
        assertEquals(listOf(1, 3), picks)
    }

    @Test
    fun backOrAnOutsideTapBringsTheOldChipBackAndTheTapGoesNowhere() {
        val page = rig.mount(FIVE)
        val chip = rig.chip(page.activity)
        val entry = rig.field(page.activity)
        rig.shell.onMain { entry.input.setText(TYPED) }
        open(chip)
        rig.turn(chip, 1)
        rig.shell.pressBack()
        assertFalse(visible(chip.strip))
        assertEquals("Agent, Alpha, 1 of 5", said(chip))
        open(chip)
        rig.turn(chip, 1)
        rig.tapMiddle(rig.send(page.activity))
        assertFalse(visible(chip.strip))
        assertEquals("Agent, Alpha, 1 of 5", said(chip))
        assertTrue("the tap did not press Send", page.owner.sent.isEmpty())
        open(chip)
        rig.tapMiddle(entry.input)
        assertFalse(visible(chip.strip))
        assertFalse("the tap did not focus the field", rig.shell.onMain { entry.input.isFocused })
        assertEquals(TYPED, rig.shell.onMain { entry.value })
    }

    @Test
    fun twoAgentsShowBothNamesAndDoNotLoopAndOneAgentShowsNeither() {
        val page = rig.mount(FIVE.take(2))
        val chip = rig.chip(page.activity)
        open(chip)
        assertEquals(listOf("Alpha", "Birch"), rig.names(chip))
        assertEquals("Alpha", rig.centred(chip).text.toString())
        rig.turn(chip, -1)
        assertEquals("a drag toward the empty side stops", "Alpha", rig.centred(chip).text.toString())
        rig.shot(page.screen.root, "two-dark")
        val one = rig.swap(page, FIVE.take(1))
        val none = rig.chip(one.activity)
        rig.shell.onMain { none.open() }
        assertEquals(View.GONE, rig.shell.onMain { none.visibility })
        assertFalse(visible(none.strip))
    }

    @Test
    fun aLongNameIsOneEllipsisedLineAndTheChipStaysWithinTheStripWidth() {
        val page = rig.mount(listOf("Alpha", LONG, "Delta"), forward = 1)
        val chip = rig.chip(page.activity)
        val name = rig.shell.onMain { chip.all<TextView>().single { it.text.toString() == LONG } }
        val cap = chip.resources.displayMetrics.widthPixels * STRIP_PERCENT / PERCENT
        assertTrue("chip ${rig.bounds(chip).width()} > $cap", rig.bounds(chip).width() <= cap)
        assertTrue(rig.shell.onMain { name.layout.lineCount == 1 && name.layout.getEllipsisCount(0) > 0 })
        open(chip)
        val centred = rig.centred(chip)
        assertTrue(rig.shell.onMain { centred.layout.lineCount == 1 && centred.layout.getEllipsisCount(0) > 0 })
        assertTrue(rig.bounds(centred).width() <= rig.bounds(chip.strip).width())
        rig.shot(page.screen.root, "long-dark")
    }

    @Test
    fun aNewAgentListKeepsTheActiveCentredFallsHomeOrCloses() {
        val page = rig.mount(FIVE.take(3), forward = 1)
        val chip = rig.chip(page.activity)
        open(chip)
        rig.shell.onMain { page.screen.render(rig.facts(FIVE.take(4))) }
        rig.shell.settle()
        assertTrue(visible(chip.strip))
        assertEquals("Birch", rig.centred(chip).text.toString())
        assertEquals(listOf("Alpha", "Birch", "Cedar", "Delta"), rig.names(chip))
        rig.shell.onMain { page.screen.render(rig.facts(listOf("Alpha", "Cedar", "Delta"))) }
        rig.shell.settle()
        assertEquals("the home agent", "Alpha", rig.centred(chip).text.toString())
        assertEquals("Agent, Alpha, 1 of 3", said(chip))
        rig.shell.onMain { page.screen.render(rig.facts(listOf("Alpha", "Cedar"))) }
        rig.shell.settle()
        assertEquals(listOf("Alpha", "Cedar"), rig.names(chip))
        rig.shell.onMain { page.screen.render(rig.facts(listOf("Alpha"))) }
        rig.shell.settle()
        assertFalse(visible(chip.strip))
        assertEquals(View.GONE, rig.shell.onMain { chip.visibility })
    }

    @Test
    fun theKeyboardAndTheTypedTextStayWhenHePicks() {
        val page = rig.mount(FIVE)
        val chip = rig.chip(page.activity)
        val entry = rig.field(page.activity)
        val keyboard = page.activity.getSystemService(InputMethodManager::class.java)
        rig.shell.onMain {
            entry.input.setText(TYPED)
            entry.input.requestFocus()
            keyboard?.showSoftInput(entry.input, 0)
        }
        Thread.sleep(KEYBOARD_MS)
        val ime = { rig.shell.onMain { entry.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true } }
        assertTrue("the keyboard is open", ime())
        open(chip)
        rig.turn(chip, 1)
        rig.tapMiddle(rig.centred(chip))
        assertEquals("Agent, Birch, 2 of 5", said(chip))
        assertTrue("the keyboard stays open", ime())
        assertEquals(TYPED, rig.shell.onMain { entry.value })
        assertTrue(rig.shell.onMain { entry.input.isFocused })
        rig.shot(page.screen.root, "keyboard-dark")
    }

    @Test
    fun aStripLeftOpenIsGoneWhenThePageIsBuiltAgain() {
        val page = rig.mount(FIVE, forward = 1)
        val chip = rig.chip(page.activity)
        open(chip)
        rig.turn(chip, 1)
        rig.shell.onMain {
            val root = page.screen.root
            val parent = root.parent as android.view.ViewGroup
            parent.removeView(root)
            parent.addView(root)
        }
        rig.shell.settle()
        assertFalse(visible(chip.strip))
        assertTrue(visible(chip))
        assertEquals("Agent, Birch, 2 of 5", said(chip))
    }

    @Test
    fun talkBackReadsOneSpinnerThatStepsRoundTheLoop() {
        val page = rig.mount(FIVE.take(3), forward = 2)
        val chip = rig.chip(page.activity)
        val entry = rig.field(page.activity)
        val node = rig.shell.onMain { chip.createAccessibilityNodeInfo() }
        assertEquals(Spinner::class.java.name, node.className)
        assertTrue(node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD))
        assertEquals("Agent, Cedar, 3 of 3", said(chip))
        val expand = rig.shell.onMain { checkNotNull(entry.expand) } // the expand glyph follows the field
        assertEquals(entry.input.id, rig.shell.onMain { expand.accessibilityTraversalAfter })
        assertEquals(expand.id, rig.shell.onMain { chip.accessibilityTraversalAfter })
        val send = rig.send(page.activity) // found off the main thread: rig.send reads on it itself
        assertEquals(chip.id, rig.shell.onMain { send.accessibilityTraversalAfter })
        assertTrue(rig.shell.onMain { chip.performAccessibilityAction(FORWARD, null) })
        assertEquals("past the last comes the first", "Agent, Alpha, 1 of 3", said(chip))
        assertFalse(visible(chip.strip))
        val two = rig.swap(page, FIVE.take(2), forward = 1)
        val pair = rig.chip(two.activity)
        assertFalse("no loop with two", rig.shell.onMain { pair.performAccessibilityAction(FORWARD, null) })
        assertEquals("Agent, Birch, 2 of 2", said(pair))
    }

    @Test
    fun withAnimationsOffTheSwapIsInstantAndAFlingStopsAtTheFinger() {
        val before = display.shell("settings get global animator_duration_scale").trim()
        try {
            rig.scale("0")
            val page = rig.mount(FIVE)
            val chip = rig.chip(page.activity)
            val swapped = rig.shell.onMain { chip.performClick().let { chip.visibility to chip.strip.visibility } }
            assertEquals(View.INVISIBLE to View.VISIBLE, swapped)
            assertEquals(null, rig.shell.onMain { chip.strip.animation })
            rig.fling(chip)
            Thread.sleep(SETTLE_FLING_MS)
            assertEquals("the strip stops at the finger", "Birch", rig.centred(chip).text.toString())
            rig.scale("1")
            rig.fling(chip)
            Thread.sleep(SETTLE_FLING_MS)
            val strip = rig.bounds(chip.strip)
            assertTrue(abs(rig.bounds(rig.centred(chip)).exactCenterX() - strip.exactCenterX()) <= 1f)
        } finally {
            display.shell("settings put global animator_duration_scale ${before.ifEmpty { "1" }}")
        }
    }

    @Test
    fun theChipAndTheStripTakeTheirColoursFromTheLightTheme() = colours(dark = false)

    @Test
    fun theChipAndTheStripTakeTheirColoursFromTheDarkTheme() = colours(dark = true)

    @Test
    fun theNameFillHasFourDpOfGlassOnEverySide() {
        val page = rig.mount(FIVE, forward = 2)
        val four = KitStyle(page.activity).px(Space.Phone.XS_DP)
        open(rig.chip(page.activity))
        val gaps = rig.fillGaps(rig.chip(page.activity))
        val ends = abs(gaps[1] - four) <= 1 && abs(gaps.last() - four) <= 1
        assertTrue("top ${gaps[1]}, bottom ${gaps.last()}, wanted $four", ends)
        assertTrue("left ${gaps.first()}, right ${gaps[2]}, at least $four", gaps.first() >= four && gaps[2] >= four)
        val long = rig.swap(page, listOf("Alpha", LONG, "Delta"), forward = 1)
        open(rig.chip(long.activity))
        val longGaps = rig.fillGaps(rig.chip(long.activity))
        assertTrue("a long name: $longGaps, wanted $four on every side", longGaps.all { abs(it - four) <= 1 })
        rig.shot(long.screen.root, "glass-gap-dark")
    }

    @Test
    fun zzHoldTheShotLinesForThePoll() = Thread.sleep(HOLD_MS)

    private fun colours(dark: Boolean) {
        val nightBefore = display.shell("cmd uimode night").trim()
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        try {
            val page = rig.mount(FIVE, forward = 2)
            val chip = rig.chip(page.activity)
            val style = KitStyle(page.activity)
            val glass = ColorUtils.setAlphaComponent(style.surface, GLASS_PERCENT * OPAQUE / PERCENT)
            val pill = rig.shell.onMain { (chip.getChildAt(0) as LinearLayout).background as GradientDrawable }
            assertEquals(glass, pill.color?.defaultColor)
            open(chip)
            val inset = rig.shell.onMain { chip.strip.background as InsetDrawable }
            assertEquals(glass, (inset.drawable as GradientDrawable).color?.defaultColor)
            val centred = rig.centred(chip)
            assertEquals(style.surfaceVariant, (centred.background as GradientDrawable).color?.defaultColor)
            assertEquals(style.onSurface, centred.currentTextColor)
            val neighbour = rig.shell.onMain { chip.strip.all<TextView>().first { it.background == null } }
            assertEquals(style.muted, neighbour.currentTextColor)
            rig.shot(page.screen.root, if (dark) "theme-dark" else "theme-light")
        } finally {
            display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        }
    }

    private companion object {
        private val FIVE = listOf("Alpha", "Birch", "Cedar", "Delta", "Ember")
        private const val LONG = "Cedar-with-a-very-long-profile-name-that-goes-on-and-on-and-onok"
        private const val TYPED = "Thanks, send it"
        private const val FORWARD = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        private const val MARGIN_DP = 16
        private const val STRIP_PERCENT = 57
        private const val PERCENT = 100
        private const val GLASS_PERCENT = 68
        private const val OPAQUE = 255
        private const val AWAY_DP = 160f
        private const val GAP_MS = 30L
        private const val STEP_RUNS = 4
        private const val RUN_STEPS = 3
        private const val KEYBOARD_MS = 2_000L
        private const val SETTLE_FLING_MS = 1_500L
        private const val NIGHT_MS = 2_000L
        private const val HOLD_MS = 45_000L
    }
}
